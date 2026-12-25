package dev.faultline.platform.telemetry;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.http.HttpMethod;
import org.springframework.http.server.observation.ServerRequestObservationContext;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.filter.ServerHttpObservationFilter;

final class AccessLog extends OncePerRequestFilter {

  static final String TRACE = "faultline.trace";

  private static final Logger LOG = LoggerFactory.getLogger(AccessLog.class);
  private static final String HEALTH = "/actuator/health";
  private static final List<HttpMethod> METHODS = List.of(HttpMethod.values());

  static boolean isHealthCheck(HttpServletRequest request) {
    String address = request.getRequestURI();
    return address.equals(HEALTH) || address.startsWith(HEALTH + "/");
  }

  static String method(HttpServletRequest request) {
    HttpMethod method = HttpMethod.valueOf(request.getMethod());
    return METHODS.contains(method) ? method.name() : "other";
  }

  @Override
  protected boolean shouldNotFilter(HttpServletRequest request) {
    return isHealthCheck(request);
  }

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    request.setAttribute(TRACE, MDC.get("traceId"));
    long start = System.nanoTime();
    int status = HttpServletResponse.SC_INTERNAL_SERVER_ERROR;
    try {
      chain.doFilter(request, response);
      status = response.getStatus();
    } finally {
      say(request, status, start);
    }
  }

  private static void say(HttpServletRequest request, int status, long start) {
    if (status != HttpServletResponse.SC_UNAUTHORIZED) {
      String route = route(request);
      LOG.atInfo()
          .addKeyValue("event", "http.request")
          .addKeyValue("route", route)
          .addKeyValue("status", status)
          .addKeyValue("ms", (System.nanoTime() - start) / 1_000_000)
          .log("{} {} {}", method(request), route, status);
    }
  }

  private static String route(HttpServletRequest request) {
    return ServerHttpObservationFilter.findObservationContext(request)
        .map(ServerRequestObservationContext::getPathPattern)
        .orElse("none");
  }
}
