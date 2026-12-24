package dev.faultline.gateway.adapter.session;

import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import dev.faultline.platform.identity.Permission;
import dev.faultline.platform.tenancy.Tenant;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import java.text.ParseException;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpHeaders;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

@RestController
class SessionController {

  private static final Duration LONGEST_LOGIN = Duration.ofHours(8);
  private static final String BEARER = "Bearer ";

  private final Tenants tenants;
  private final Clock clock;

  SessionController(Tenants tenants, Clock clock) {
    this.tenants = tenants;
    this.clock = clock;
  }

  record User(String id, String name, List<String> roles) {}

  record Operator(UUID id, String slug, String name, String zone) {}

  record Session(
      User user,
      @Nullable Operator tenant,
      List<String> permissions,
      String csrfToken,
      int idleSeconds,
      long endsInSeconds) {}

  @GetMapping("/api/session")
  Session session(
      @AuthenticationPrincipal @Nullable OidcUser person,
      @RequestHeader(HttpHeaders.AUTHORIZATION) String authorization,
      CsrfToken csrf,
      HttpServletRequest request)
      throws ParseException {
    HttpSession session = request.getSession(false);
    if (person == null || session == null) {
      throw AccessTokens.signInFirst();
    }
    JWTClaimsSet token =
        SignedJWT.parse(authorization.substring(BEARER.length())).getJWTClaimsSet();
    List<String> roles =
        Objects.requireNonNullElse(token.getStringListClaim("roles"), List.<String>of());
    String tenant = token.getStringClaim("tenant_id");
    return new Session(
        new User(person.getSubject(), person.getFullName(), roles),
        tenant == null ? null : operator(tenants.active(tenant)),
        Permission.codesOf(roles),
        csrf.getToken(),
        session.getMaxInactiveInterval(),
        LONGEST_LOGIN.minusMillis(clock.millis() - session.getCreationTime()).toSeconds());
  }

  private static Operator operator(Tenant tenant) {
    return new Operator(tenant.id(), tenant.slug(), tenant.name(), tenant.zone());
  }
}
