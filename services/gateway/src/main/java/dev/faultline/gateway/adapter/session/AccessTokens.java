package dev.faultline.gateway.adapter.session;

import dev.faultline.platform.web.Problems;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient;
import org.springframework.security.oauth2.core.OAuth2AuthorizationException;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.security.oauth2.core.OAuth2RefreshToken;
import org.springframework.security.oauth2.core.endpoint.OAuth2AccessTokenResponse;
import org.springframework.session.Session;
import org.springframework.session.SessionRepository;
import org.springframework.stereotype.Component;
import org.springframework.web.ErrorResponseException;

@Component
class AccessTokens {

  static final String TOKENS = "tokens";

  private static final Logger LOG = LoggerFactory.getLogger(AccessTokens.class);
  private static final Duration ENDS_SOON = Duration.ofSeconds(60);
  private static final Duration ENOUGH_FOR_ONE_CALL = Duration.ofSeconds(10);

  private final Keycloak keycloak;
  private final SessionRepository<Session> sessions;
  private final SessionLock locks;
  private final Clock clock;

  @SuppressWarnings("unchecked")
  AccessTokens(Keycloak keycloak, SessionRepository<?> sessions, SessionLock locks, Clock clock) {
    this.keycloak = keycloak;
    this.sessions = (SessionRepository<Session>) sessions;
    this.locks = locks;
    this.clock = clock;
  }

  String current(String session, @Nullable OAuth2AuthorizedClient held) {
    if (held == null) {
      throw signInFirst();
    }
    if (lasts(held, ENDS_SOON)) {
      return held.getAccessToken().getTokenValue();
    }
    boolean good = lasts(held, ENOUGH_FOR_ONE_CALL);
    UUID key = good ? locks.tryNow(session) : locks.waitFor(session);
    if (key == null) {
      if (good) {
        return held.getAccessToken().getTokenValue();
      }
      throw away();
    }
    try {
      return renewed(session);
    } finally {
      locks.free(session, key);
    }
  }

  private String renewed(String id) {
    Session session = sessions.findById(id);
    OAuth2AuthorizedClient held = session == null ? null : session.getAttribute(TOKENS);
    if (held == null) {
      throw signInFirst();
    }
    if (!lasts(held, ENDS_SOON)) {
      try {
        held = renewed(held);
        session.setAttribute(TOKENS, held);
        sessions.save(session);
      } catch (OAuth2AuthorizationException refused) {
        if (OAuth2ErrorCodes.INVALID_GRANT.equals(refused.getError().getErrorCode())) {
          sessions.deleteById(id);
          throw signInFirst();
        }
        LOG.warn("an access token could not be renewed: {}", refused.getMessage());
        if (!lasts(held, Duration.ZERO)) {
          throw away();
        }
      }
    }
    return held.getAccessToken().getTokenValue();
  }

  private OAuth2AuthorizedClient renewed(OAuth2AuthorizedClient held) {
    OAuth2RefreshToken login = Objects.requireNonNull(held.getRefreshToken());
    OAuth2AccessTokenResponse answer = keycloak.renew(held.getAccessToken(), login);
    return new OAuth2AuthorizedClient(
        held.getClientRegistration(),
        held.getPrincipalName(),
        answer.getAccessToken(),
        Objects.requireNonNullElse(answer.getRefreshToken(), login));
  }

  private boolean lasts(OAuth2AuthorizedClient held, Duration longer) {
    return clock.instant().plus(longer).isBefore(end(held));
  }

  private static Instant end(OAuth2AuthorizedClient held) {
    return Objects.requireNonNull(held.getAccessToken().getExpiresAt());
  }

  static ErrorResponseException signInFirst() {
    return Problems.refusal(HttpStatus.UNAUTHORIZED, "unauthenticated", "Sign in first.");
  }

  static ErrorResponseException away() {
    return Problems.refusal(
        HttpStatus.SERVICE_UNAVAILABLE,
        "sign-in-unavailable",
        "The sign-in service does not answer. Try again in a moment.");
  }
}
