package dev.faultline.platform.identity;

import com.nimbusds.jose.jwk.source.JWKSource;
import com.nimbusds.jose.jwk.source.JWKSourceBuilder;
import com.nimbusds.jose.jwk.source.RateLimitReachedException;
import com.nimbusds.jose.proc.SecurityContext;
import com.nimbusds.jose.util.DefaultResourceRetriever;
import com.nimbusds.jose.util.health.HealthStatus;
import dev.faultline.platform.audit.Audit;
import dev.faultline.platform.tenancy.TenantDirectory;
import dev.faultline.platform.web.Problems;
import jakarta.servlet.DispatcherType;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.AuthenticationServiceException;
import org.springframework.security.config.ObjectPostProcessor;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.jwt.JwtAudienceValidator;
import org.springframework.security.oauth2.jwt.JwtClaimNames;
import org.springframework.security.oauth2.jwt.JwtClaimValidator;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtIssuerValidator;
import org.springframework.security.oauth2.jwt.JwtTimestampValidator;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.server.resource.web.authentication.BearerTokenAuthenticationFilter;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.intercept.AuthorizationFilter;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.firewall.HttpFirewall;
import org.springframework.security.web.firewall.StrictHttpFirewall;
import org.springframework.web.servlet.HandlerExceptionResolver;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

@AutoConfiguration(
    afterName = "dev.faultline.platform.tenancy.TenancyAutoConfiguration",
    beforeName = {
      "org.springframework.boot.security.autoconfigure.UserDetailsServiceAutoConfiguration",
      "org.springframework.boot.security.autoconfigure.web.servlet.ServletWebSecurityAutoConfiguration"
    })
@ConditionalOnClass(BearerTokenAuthenticationFilter.class)
@EnableConfigurationProperties(IdentitySettings.class)
class IdentityAutoConfiguration {

  private static final Logger LOG = LoggerFactory.getLogger(IdentityAutoConfiguration.class);
  private static final String AUDIENCE = "faultline-api";
  private static final String INTERNAL_AUDIENCE = "faultline-internal";
  private static final Duration CLOCK_DIFFERENCE = Duration.ofSeconds(30);
  private static final Duration KEYS_ARE_FRESH = Duration.ofMinutes(10);
  private static final Duration KEYS_OUTLIVE_AN_OUTAGE = Duration.ofHours(1);
  private static final Duration BETWEEN_KEY_REQUESTS = Duration.ofSeconds(30);
  private static final Duration KEY_REQUEST = Duration.ofSeconds(2);
  private static final int KEY_BYTES = 64 * 1024;

  private final AtomicBoolean keysAreAway = new AtomicBoolean();

  @Bean
  JWKSource<SecurityContext> signingKeys(IdentitySettings settings) {
    int timeout = Math.toIntExact(KEY_REQUEST.toMillis());
    return JWKSourceBuilder.<SecurityContext>create(
            settings.keys(), new DefaultResourceRetriever(timeout, timeout, KEY_BYTES))
        .cache(KEYS_ARE_FRESH.toMillis(), Duration.ofSeconds(15).toMillis())
        .healthReporting(
            report -> keysAreAway.set(report.getHealthStatus() == HealthStatus.NOT_HEALTHY))
        .rateLimited(BETWEEN_KEY_REQUESTS.toMillis())
        .outageTolerant(KEYS_OUTLIVE_AN_OUTAGE.toMillis())
        .build();
  }

  @Bean
  JwtDecoder jwtDecoder(JWKSource<SecurityContext> keys, IdentitySettings settings) {
    return decoder(keys, settings, AUDIENCE);
  }

  private static JwtDecoder decoder(
      JWKSource<SecurityContext> keys, IdentitySettings settings, String audience) {
    NimbusJwtDecoder decoder = NimbusJwtDecoder.withJwkSource(keys).build();
    decoder.setJwtValidator(
        new DelegatingOAuth2TokenValidator<>(
            List.of(
                new JwtTimestampValidator(CLOCK_DIFFERENCE),
                new JwtClaimValidator<>(JwtClaimNames.EXP, Objects::nonNull),
                new JwtClaimValidator<>("typ", "Bearer"::equals),
                new JwtIssuerValidator(settings.issuer()),
                new JwtAudienceValidator(audience))));
    return decoder;
  }

  @Bean
  HttpFirewall unknownMethodsReachTheEndpoints() {
    StrictHttpFirewall firewall = new StrictHttpFirewall();
    firewall.setAllowedHttpMethods(
        List.of("DELETE", "GET", "HEAD", "OPTIONS", "PATCH", "POST", "PUT", "QUERY"));
    return firewall;
  }

  @Bean
  @Order(1)
  SecurityFilterChain probes(HttpSecurity http) {
    return http.securityMatcher("/actuator/**")
        .authorizeHttpRequests(paths -> paths.anyRequest().permitAll())
        .sessionManagement(
            session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
        .csrf(foreign -> foreign.csrfTokenRepository(new CookieCsrfTokenRepository()))
        .logout(AbstractHttpConfigurer::disable)
        .requestCache(AbstractHttpConfigurer::disable)
        .build();
  }

  @Bean
  @Order(2)
  SecurityFilterChain internal(
      HttpSecurity http,
      JWKSource<SecurityContext> keys,
      IdentitySettings settings,
      @Qualifier("handlerExceptionResolver") HandlerExceptionResolver problems) {
    return withToken(
            http.securityMatcher("/internal/**"),
            decoder(keys, settings, INTERNAL_AUDIENCE),
            problems)
        .build();
  }

  @Bean
  @Order(3)
  SecurityFilterChain protectedByToken(
      HttpSecurity http,
      JwtDecoder tokens,
      ObjectProvider<TenantDirectory> tenants,
      @Qualifier("handlerExceptionResolver") HandlerExceptionResolver problems) {
    TenantDirectory known = tenants.getIfAvailable();
    if (known == null) {
      return http.authorizeHttpRequests(
              paths ->
                  paths
                      .dispatcherTypeMatchers(DispatcherType.ERROR)
                      .permitAll()
                      .anyRequest()
                      .denyAll())
          .sessionManagement(
              session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
          .csrf(foreign -> foreign.csrfTokenRepository(new CookieCsrfTokenRepository()))
          .logout(AbstractHttpConfigurer::disable)
          .requestCache(AbstractHttpConfigurer::disable)
          .build();
    }
    return withToken(http, tokens, problems)
        .addFilterAfter(new TenantFilter(known, problems), AuthorizationFilter.class)
        .build();
  }

  private HttpSecurity withToken(
      HttpSecurity http, JwtDecoder decoder, HandlerExceptionResolver problems) {
    AuthenticationEntryPoint signInFirst =
        (request, response, refused) -> {
          response.setHeader(HttpHeaders.WWW_AUTHENTICATE, "Bearer");
          problems.resolveException(
              request,
              response,
              null,
              Problems.refusal(HttpStatus.UNAUTHORIZED, "unauthenticated", "Sign in first."));
        };
    AuthenticationEntryPoint keysAway =
        (request, response, outage) -> {
          LOG.warn("the signing keys cannot be loaded: {}", outage.getMessage());
          problems.resolveException(
              request,
              response,
              null,
              Problems.refusal(
                  HttpStatus.SERVICE_UNAVAILABLE,
                  "sign-in-unavailable",
                  "The sign-in service does not answer. Try again in a moment."));
        };
    return http.authorizeHttpRequests(
            paths ->
                paths
                    .dispatcherTypeMatchers(DispatcherType.ERROR)
                    .permitAll()
                    .anyRequest()
                    .authenticated())
        .oauth2ResourceServer(
            tokens ->
                tokens
                    .jwt(jwt -> jwt.decoder(decoder))
                    .authenticationEntryPoint(signInFirst)
                    .withObjectPostProcessor(
                        new ObjectPostProcessor<BearerTokenAuthenticationFilter>() {
                          @Override
                          public <F extends BearerTokenAuthenticationFilter> F postProcess(
                              F filter) {
                            filter.setAuthenticationFailureHandler(
                                (request, response, refused) ->
                                    (cannotBeChecked(refused) ? keysAway : signInFirst)
                                        .commence(request, response, refused));
                            return filter;
                          }
                        }))
        .sessionManagement(
            session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
        .csrf(foreign -> foreign.csrfTokenRepository(new CookieCsrfTokenRepository()))
        .exceptionHandling(
            refusals ->
                refusals.accessDeniedHandler(
                    (request, response, refused) -> signInFirst.commence(request, response, null)))
        .logout(AbstractHttpConfigurer::disable)
        .requestCache(AbstractHttpConfigurer::disable);
  }

  @Bean
  WebMvcConfigurer checksPermissions(ObjectProvider<Audit> audit) {
    return new WebMvcConfigurer() {
      @Override
      public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(new PermissionCheck(audit::getIfAvailable));
      }
    };
  }

  @Bean
  SmartInitializingSingleton refusesUnguardedEndpoints(
      @Qualifier("requestMappingHandlerMapping") RequestMappingHandlerMapping endpoints) {
    return PermissionCheck.refusesUnguarded(endpoints);
  }

  private boolean cannotBeChecked(Throwable refused) {
    if (!(refused instanceof AuthenticationServiceException)) {
      return false;
    }
    for (Throwable cause = refused; cause != null; cause = cause.getCause()) {
      if (cause instanceof RateLimitReachedException) {
        return keysAreAway.get();
      }
    }
    return true;
  }
}
