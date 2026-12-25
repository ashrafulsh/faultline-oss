package dev.faultline.gateway.adapter.session;

import io.micrometer.core.instrument.MeterRegistry;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.data.redis.serializer.RedisSerializer;
import org.springframework.http.HttpHeaders;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.annotation.web.configurers.HeadersConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.registration.InMemoryClientRegistrationRepository;
import org.springframework.security.oauth2.jwt.JwtDecoderFactory;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.intercept.AuthorizationFilter;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfFilter;
import org.springframework.security.web.csrf.HttpSessionCsrfTokenRepository;
import org.springframework.security.web.header.HeaderWriterFilter;
import org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter.ReferrerPolicy;
import org.springframework.security.web.util.matcher.AndRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.session.SessionRepository;
import org.springframework.session.web.http.CookieSerializer;
import org.springframework.web.client.RestClient;
import org.springframework.web.servlet.HandlerExceptionResolver;
import org.springframework.web.util.WebUtils;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(GatewaySettings.class)
class BrowserSecurity {

  static final String CSRF_HEADER = "X-CSRF-Token";
  static final String COOKIE = "FLSESSION";

  private static final String LOGOUT = "/logout";
  private static final String SIGNED_IN =
      HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY;
  private static final String SAFE_PAGE =
      "default-src 'self'; frame-ancestors 'none'; object-src 'none'; base-uri 'self';"
          + " style-src 'self' 'unsafe-inline'";

  private static final RequestMatcher CHANGES_WITH_THE_COOKIE =
      new AndRequestMatcher(CsrfFilter.DEFAULT_CSRF_MATCHER, BrowserSecurity::hasTheCookie);

  @Bean
  RedisSerializer<Object> springSessionDefaultRedisSerializer(GatewaySettings settings) {
    return new SessionCipher(settings.sessionKey(), BrowserSecurity.class.getClassLoader());
  }

  @Bean
  static BeanPostProcessor sessionsAsWeNeedThem(ObjectProvider<GatewaySettings> settings) {
    return new BeanPostProcessor() {
      @Override
      public Object postProcessAfterInitialization(Object bean, String name) {
        return switch (bean) {
          case SessionRepository<?> stored -> new ReadableSessions<>(stored);
          case CookieSerializer cookies ->
              new CookieWherePeopleSignIn(cookies, () -> settings.getObject().sessionKey());
          default -> bean;
        };
      }
    };
  }

  @Bean
  Tenants tenants(GatewaySettings settings, RestClient.Builder clients) {
    return new Tenants(Tenants.at(settings.inventory(), clients));
  }

  @Bean
  ClientRegistrationRepository clients(Keycloak keycloak) {
    return new InMemoryClientRegistrationRepository(keycloak.client());
  }

  @Bean
  JwtDecoderFactory<ClientRegistration> idTokens(Keycloak keycloak) {
    return client -> keycloak.idTokens();
  }

  @Bean
  @Order(1)
  SecurityFilterChain programs(
      HttpSecurity http, @Qualifier("handlerExceptionResolver") HandlerExceptionResolver problems) {
    return http.securityMatcher(BrowserSecurity::comesWithItsOwnToken)
        .authorizeHttpRequests(paths -> paths.anyRequest().permitAll())
        .sessionManagement(
            session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
        .csrf(foreign -> foreign.requireCsrfProtectionMatcher(CHANGES_WITH_THE_COOKIE))
        .logout(AbstractHttpConfigurer::disable)
        .requestCache(AbstractHttpConfigurer::disable)
        .headers(BrowserSecurity::safe)
        .addFilterAfter(new RequestCheck(problems), HeaderWriterFilter.class)
        .addFilterBefore(new ClientAddress(), HeaderWriterFilter.class)
        .build();
  }

  @Bean
  @Order(2)
  SecurityFilterChain people(
      HttpSecurity http,
      Keycloak keycloak,
      AccessTokens tokens,
      Limits limits,
      MeterRegistry metrics,
      @Qualifier("handlerExceptionResolver") HandlerExceptionResolver problems) {
    return http.securityMatcher("/api/**", LoginStart.PATH, LoginStart.CALLBACK, LOGOUT)
        .authorizeHttpRequests(
            paths ->
                paths
                    .requestMatchers(LoginStart.PATH, LoginStart.CALLBACK, LOGOUT)
                    .permitAll()
                    .anyRequest()
                    .authenticated())
        .oauth2Login(
            login ->
                login
                    .loginPage(LoginStart.PATH)
                    .loginProcessingUrl(LoginStart.CALLBACK)
                    .authorizedClientRepository(new StoredTokens())
                    .authorizationEndpoint(
                        start -> start.authorizationRequestResolver(new LoginStart(keycloak)))
                    .tokenEndpoint(codes -> codes.accessTokenResponseClient(keycloak.codes()))
                    .successHandler(
                        (request, response, person) -> {
                          metrics.counter(LoginPages.METRIC, "result", "success").increment();
                          response.sendRedirect(ReturnPath.of(returnTo(request)));
                        })
                    .failureHandler(
                        (request, response, refused) -> {
                          HttpSession session = request.getSession(false);
                          if (session != null && session.getAttribute(SIGNED_IN) != null) {
                            response.sendRedirect("/");
                            return;
                          }
                          metrics.counter(LoginPages.METRIC, "result", "failed").increment();
                          response.sendRedirect(LoginStart.page("failed", returnTo(request)));
                        }))
        .logout(
            logout ->
                logout
                    .logoutUrl(LOGOUT)
                    .addLogoutHandler(
                        (request, response, person) -> {
                          OAuth2AuthorizedClient held = StoredTokens.of(request);
                          if (held != null) {
                            keycloak.end(Objects.requireNonNull(held.getRefreshToken()));
                          }
                        })
                    .logoutSuccessHandler(
                        (request, response, person) ->
                            response.setStatus(HttpServletResponse.SC_NO_CONTENT)))
        .csrf(
            foreign ->
                foreign
                    .csrfTokenRepository(tokenInTheSession())
                    .requireCsrfProtectionMatcher(CHANGES_WITH_THE_COOKIE))
        .exceptionHandling(
            refusals ->
                refusals
                    .authenticationEntryPoint(
                        (request, response, refused) ->
                            problems.resolveException(
                                request, response, null, AccessTokens.signInFirst()))
                    .accessDeniedHandler(
                        (request, response, refused) ->
                            problems.resolveException(
                                request,
                                response,
                                null,
                                request.getSession(false) == null
                                    ? AccessTokens.signInFirst()
                                    : RequestCheck.foreign())))
        .requestCache(AbstractHttpConfigurer::disable)
        .headers(BrowserSecurity::safe)
        .addFilterAfter(new RequestCheck(problems), HeaderWriterFilter.class)
        .addFilterBefore(new ClientAddress(), HeaderWriterFilter.class)
        .addFilterAfter(new RequestLimit(limits, metrics, problems), CsrfFilter.class)
        .addFilterAfter(new TokenRelay(tokens, problems), AuthorizationFilter.class)
        .build();
  }

  @Bean
  @Order(3)
  SecurityFilterChain openPages(HttpSecurity http) {
    return http.authorizeHttpRequests(paths -> paths.anyRequest().permitAll())
        .sessionManagement(
            session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
        .csrf(foreign -> foreign.csrfTokenRepository(new CookieCsrfTokenRepository()))
        .logout(AbstractHttpConfigurer::disable)
        .requestCache(AbstractHttpConfigurer::disable)
        .headers(BrowserSecurity::safe)
        .build();
  }

  static boolean hasTheCookie(HttpServletRequest request) {
    return WebUtils.getCookie(request, COOKIE) != null;
  }

  private static boolean comesWithItsOwnToken(HttpServletRequest request) {
    return request.getRequestURI().startsWith("/api/")
        && request.getHeader(HttpHeaders.AUTHORIZATION) != null
        && !hasTheCookie(request);
  }

  private static HttpSessionCsrfTokenRepository tokenInTheSession() {
    HttpSessionCsrfTokenRepository tokens = new HttpSessionCsrfTokenRepository();
    tokens.setHeaderName(CSRF_HEADER);
    return tokens;
  }

  private static @Nullable String returnTo(HttpServletRequest request) {
    HttpSession session = request.getSession(false);
    return session == null ? null : (String) session.getAttribute(LoginStart.RETURN_TO);
  }

  private static void safe(HeadersConfigurer<HttpSecurity> headers) {
    headers
        .contentSecurityPolicy(policy -> policy.policyDirectives(SAFE_PAGE))
        .referrerPolicy(policy -> policy.policy(ReferrerPolicy.SAME_ORIGIN));
  }
}
