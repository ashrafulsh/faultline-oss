package dev.faultline.gateway.adapter.session;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Map;
import java.util.Set;
import org.springframework.http.HttpHeaders;
import org.springframework.web.ErrorResponseException;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.servlet.HandlerExceptionResolver;

final class TokenRelay extends OncePerRequestFilter {

  private static final Set<String> KEPT_HERE =
      Set.of(HttpHeaders.COOKIE, BrowserSecurity.CSRF_HEADER);

  private final AccessTokens tokens;
  private final HandlerExceptionResolver problems;

  TokenRelay(AccessTokens tokens, HandlerExceptionResolver problems) {
    this.tokens = tokens;
    this.problems = problems;
  }

  @Override
  protected boolean shouldNotFilter(HttpServletRequest request) {
    return !request.getRequestURI().startsWith("/api/");
  }

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    String token;
    try {
      token = tokens.current(request.getSession().getId(), StoredTokens.of(request));
    } catch (ErrorResponseException refused) {
      problems.resolveException(request, response, null, refused);
      return;
    }
    chain.doFilter(
        new RequestWithHeaders(
            request, Map.of(HttpHeaders.AUTHORIZATION, "Bearer " + token), KEPT_HERE),
        response);
  }
}
