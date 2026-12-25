package dev.faultline.platform.identity;

import java.util.List;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

record SignedIn(@Nullable String tenant, List<String> roles) {

  private static final String PLATFORM_ROLE = "platform_admin";

  boolean isOfPlatform() {
    return tenant == null && roles.contains(PLATFORM_ROLE);
  }

  static Optional<SignedIn> current() {
    return SecurityContextHolder.getContext().getAuthentication()
            instanceof JwtAuthenticationToken signedIn
        ? Optional.of(of(signedIn.getToken()))
        : Optional.empty();
  }

  private static SignedIn of(Jwt token) {
    Object roles = token.getClaim("roles");
    return new SignedIn(
        token.getClaimAsString("tenant_id"),
        roles instanceof List<?> named
            ? named.stream().filter(String.class::isInstance).map(String.class::cast).toList()
            : List.of());
  }
}
