package dev.faultline.gateway.adapter.session;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import org.springframework.http.HttpHeaders;
import org.springframework.web.ErrorResponseException;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.servlet.HandlerExceptionResolver;

final class TokenRelay extends OncePerRequestFilter {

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
    chain.doFilter(new WithToken(request, "Bearer " + token), response);
  }

  private static final class WithToken extends HttpServletRequestWrapper {

    private static final Set<String> KEPT_HERE = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);

    static {
      Collections.addAll(KEPT_HERE, HttpHeaders.COOKIE, BrowserSecurity.CSRF_HEADER);
    }

    private final String authorization;

    WithToken(HttpServletRequest request, String authorization) {
      super(request);
      this.authorization = authorization;
    }

    @Override
    public String getHeader(String name) {
      if (HttpHeaders.AUTHORIZATION.equalsIgnoreCase(name)) {
        return authorization;
      }
      return KEPT_HERE.contains(name) ? null : super.getHeader(name);
    }

    @Override
    public Enumeration<String> getHeaders(String name) {
      if (HttpHeaders.AUTHORIZATION.equalsIgnoreCase(name)) {
        return Collections.enumeration(List.of(authorization));
      }
      return KEPT_HERE.contains(name) ? Collections.emptyEnumeration() : super.getHeaders(name);
    }

    @Override
    public Enumeration<String> getHeaderNames() {
      Set<String> names = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
      names.addAll(Collections.list(super.getHeaderNames()));
      names.removeAll(KEPT_HERE);
      names.add(HttpHeaders.AUTHORIZATION);
      return Collections.enumeration(names);
    }
  }
}
