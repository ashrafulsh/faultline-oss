package dev.faultline.gateway.adapter.session;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Map;
import java.util.Set;
import org.springframework.web.filter.OncePerRequestFilter;

final class ClientAddress extends OncePerRequestFilter {

  static final String HEADER = "X-Faultline-Client";

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    chain.doFilter(
        new RequestWithHeaders(request, Map.of(HEADER, request.getRemoteAddr()), Set.of()),
        response);
  }
}
