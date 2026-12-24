package dev.faultline.gateway.adapter.session;

import jakarta.servlet.http.HttpServletRequest;
import java.util.Arrays;
import java.util.Collection;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpMethod;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient;
import org.springframework.security.oauth2.client.registration.InMemoryClientRegistrationRepository;
import org.springframework.security.oauth2.client.web.DefaultOAuth2AuthorizationRequestResolver;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizationRequestCustomizers;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizationRequestResolver;
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationRequest;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.web.util.UriComponentsBuilder;

final class LoginStart implements OAuth2AuthorizationRequestResolver {

  static final String PATH = "/login";
  static final String CALLBACK = "/login/callback";
  static final String RETURN_TO = "returnTo";

  static final RequestMatcher REQUEST =
      PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.GET, PATH);
  private static final Collection<@Nullable String> OWN_PAGE = Arrays.asList("same-origin", "none");

  private final Keycloak keycloak;
  private final DefaultOAuth2AuthorizationRequestResolver requests;

  LoginStart(Keycloak keycloak) {
    this.keycloak = keycloak;
    requests =
        new DefaultOAuth2AuthorizationRequestResolver(
            new InMemoryClientRegistrationRepository(keycloak.client()));
    requests.setAuthorizationRequestCustomizer(
        OAuth2AuthorizationRequestCustomizers.withPkce()
            .andThen(
                login ->
                    login.additionalParameters(parameters -> parameters.put("prompt", "login"))));
  }

  @Override
  public @Nullable OAuth2AuthorizationRequest resolve(HttpServletRequest request) {
    if (!REQUEST.matches(request) || !keycloak.answers()) {
      return null;
    }
    endTheLoginBefore(request);
    request.getSession().setAttribute(RETURN_TO, ReturnPath.askedBy(request));
    return resolve(request, keycloak.client().getRegistrationId());
  }

  @Override
  public OAuth2AuthorizationRequest resolve(HttpServletRequest request, String registration) {
    return requests.resolve(request, registration);
  }

  private void endTheLoginBefore(HttpServletRequest request) {
    OAuth2AuthorizedClient held = StoredTokens.of(request);
    if (held != null && OWN_PAGE.contains(request.getHeader("Sec-Fetch-Site"))) {
      keycloak.end(Objects.requireNonNull(held.getRefreshToken()));
      request.getSession().invalidate();
    }
  }

  static String page(String reason, @Nullable String returnTo) {
    return UriComponentsBuilder.fromPath("/sign-in/" + reason)
        .queryParam(RETURN_TO, "{page}")
        .encode()
        .build(Map.of("page", ReturnPath.of(returnTo)))
        .toString();
  }
}
