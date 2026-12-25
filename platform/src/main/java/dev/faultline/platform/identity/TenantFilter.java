package dev.faultline.platform.identity;

import dev.faultline.platform.tenancy.Tenant;
import dev.faultline.platform.tenancy.TenantContext;
import dev.faultline.platform.tenancy.TenantDirectory;
import dev.faultline.platform.web.Problems;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.web.ErrorResponseException;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.servlet.HandlerExceptionResolver;

final class TenantFilter extends OncePerRequestFilter {

  private final TenantDirectory tenants;
  private final HandlerExceptionResolver problems;

  TenantFilter(TenantDirectory tenants, HandlerExceptionResolver problems) {
    this.tenants = tenants;
    this.problems = problems;
  }

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    Optional<SignedIn> person = SignedIn.current();
    String claim = person.map(SignedIn::tenant).orElse(null);
    if (claim == null && !person.map(SignedIn::isOfPlatform).orElse(false)) {
      chain.doFilter(request, response);
      return;
    }
    UUID tenant;
    try {
      tenant = claim == null ? Tenant.PLATFORM : active(claim);
    } catch (ErrorResponseException | DataAccessException refused) {
      if (problems.resolveException(request, response, null, refused) == null) {
        throw refused;
      }
      return;
    }
    TenantContext.<Void, IOException>call(
        tenant,
        () -> {
          try {
            chain.doFilter(request, response);
          } catch (ServletException failed) {
            throw new IOException(failed);
          }
          return null;
        });
  }

  private UUID active(String claim) {
    Tenant tenant =
        id(claim)
            .flatMap(tenants::find)
            .orElseThrow(
                () ->
                    Problems.refusal(
                        HttpStatus.FORBIDDEN,
                        "tenant-unknown",
                        "This login belongs to no operator of this installation."));
    if (tenant.status() == Tenant.Status.SUSPENDED) {
      throw Problems.refusal(
          HttpStatus.FORBIDDEN, "tenant-suspended", tenant.name() + " is suspended.");
    }
    return tenant.id();
  }

  private static Optional<UUID> id(String claim) {
    try {
      return Optional.of(UUID.fromString(claim));
    } catch (IllegalArgumentException notAnId) {
      return Optional.empty();
    }
  }
}
