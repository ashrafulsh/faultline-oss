package dev.faultline.gateway.adapter.session;

import com.nimbusds.jose.jwk.source.JWKSourceBuilder;
import com.nimbusds.jose.proc.SecurityContext;
import com.nimbusds.jose.util.DefaultResourceRetriever;
import java.net.MalformedURLException;
import java.net.URI;
import java.net.URL;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.http.converter.FormHttpMessageConverter;
import org.springframework.security.oauth2.client.endpoint.OAuth2AccessTokenResponseClient;
import org.springframework.security.oauth2.client.endpoint.OAuth2AuthorizationCodeGrantRequest;
import org.springframework.security.oauth2.client.endpoint.OAuth2RefreshTokenGrantRequest;
import org.springframework.security.oauth2.client.endpoint.RestClientAuthorizationCodeTokenResponseClient;
import org.springframework.security.oauth2.client.endpoint.RestClientRefreshTokenTokenResponseClient;
import org.springframework.security.oauth2.client.http.OAuth2ErrorResponseErrorHandler;
import org.springframework.security.oauth2.client.oidc.authentication.OidcIdTokenValidator;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.core.OAuth2RefreshToken;
import org.springframework.security.oauth2.core.endpoint.OAuth2AccessTokenResponse;
import org.springframework.security.oauth2.core.http.converter.OAuth2AccessTokenResponseHttpMessageConverter;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtTimestampValidator;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.stereotype.Component;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

@Component
class Keycloak {

  private static final Logger LOG = LoggerFactory.getLogger(Keycloak.class);
  private static final Duration PATIENCE = Duration.ofSeconds(5);
  private static final int PATIENCE_MS = Math.toIntExact(PATIENCE.toMillis());
  private static final int KEY_BYTES = 64 * 1024;
  private static final String PROTOCOL = "/protocol/openid-connect";

  private final ClientRegistration client;
  private final RestClient realm;
  private final RestClientRefreshTokenTokenResponseClient refresh =
      new RestClientRefreshTokenTokenResponseClient();
  private final RestClientAuthorizationCodeTokenResponseClient codes =
      new RestClientAuthorizationCodeTokenResponseClient();
  private final NimbusJwtDecoder idTokens;

  Keycloak(GatewaySettings settings) throws MalformedURLException {
    String inside = settings.keycloak() + settings.issuer().getPath();
    URL keys = URI.create(inside + PROTOCOL + "/certs").toURL();
    client =
        ClientRegistration.withRegistrationId("keycloak")
            .clientId("faultline-web")
            .clientSecret(settings.clientSecret())
            .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
            .scope("openid", "profile")
            .redirectUri(settings.address() + LoginStart.CALLBACK)
            .authorizationUri(settings.issuer() + PROTOCOL + "/auth")
            .tokenUri(inside + PROTOCOL + "/token")
            .jwkSetUri(keys.toString())
            .issuerUri(settings.issuer().toString())
            .build();
    JdkClientHttpRequestFactory requests =
        new JdkClientHttpRequestFactory(
            java.net.http.HttpClient.newBuilder().connectTimeout(PATIENCE).build());
    requests.setReadTimeout(PATIENCE);
    realm = RestClient.builder().requestFactory(requests).baseUrl(inside).build();
    OAuth2ErrorResponseErrorHandler errors = new OAuth2ErrorResponseErrorHandler();
    RestClient tokens =
        RestClient.builder()
            .requestFactory(requests)
            .configureMessageConverters(
                converters ->
                    converters
                        .addCustomConverter(new FormHttpMessageConverter())
                        .addCustomConverter(new OAuth2AccessTokenResponseHttpMessageConverter()))
            .defaultStatusHandler(
                HttpStatusCode::isError,
                (request, response) ->
                    errors.handleError(request.getURI(), request.getMethod(), response))
            .build();
    refresh.setRestClient(tokens);
    codes.setRestClient(tokens);
    idTokens =
        NimbusJwtDecoder.withJwkSource(
                JWKSourceBuilder.<SecurityContext>create(
                        keys, new DefaultResourceRetriever(PATIENCE_MS, PATIENCE_MS, KEY_BYTES))
                    .build())
            .build();
    idTokens.setJwtValidator(
        new DelegatingOAuth2TokenValidator<>(
            List.of(new JwtTimestampValidator(), new OidcIdTokenValidator(client))));
  }

  ClientRegistration client() {
    return client;
  }

  OAuth2AccessTokenResponseClient<OAuth2AuthorizationCodeGrantRequest> codes() {
    return codes;
  }

  JwtDecoder idTokens() {
    return idTokens;
  }

  boolean answers() {
    try {
      realm.get().uri("/.well-known/openid-configuration").retrieve().toBodilessEntity();
      return true;
    } catch (RestClientException away) {
      LOG.warn("Keycloak does not answer: {}", away.getMessage());
      return false;
    }
  }

  OAuth2AccessTokenResponse renew(OAuth2AccessToken access, OAuth2RefreshToken login) {
    return refresh.getTokenResponse(new OAuth2RefreshTokenGrantRequest(client, access, login));
  }

  void end(OAuth2RefreshToken login) {
    try {
      realm
          .post()
          .uri(PROTOCOL + "/logout")
          .contentType(MediaType.APPLICATION_FORM_URLENCODED)
          .body(
              MultiValueMap.fromSingleValue(
                  Map.of(
                      "client_id", client.getClientId(),
                      "client_secret", client.getClientSecret(),
                      "refresh_token", login.getTokenValue())))
          .retrieve()
          .toBodilessEntity();
    } catch (RestClientException away) {
      LOG.warn("Keycloak did not end the login: {}", away.getMessage());
    }
  }
}
