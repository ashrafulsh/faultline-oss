package dev.faultline.gateway.adapter.session;

import dev.faultline.platform.web.Problems;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import java.io.IOException;
import java.time.Duration;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.servlet.HandlerExceptionResolver;

final class RequestLimit extends OncePerRequestFilter {

  private final Limits limits;
  private final MeterRegistry metrics;
  private final HandlerExceptionResolver problems;

  RequestLimit(Limits limits, MeterRegistry metrics, HandlerExceptionResolver problems) {
    this.limits = limits;
    this.metrics = metrics;
    this.problems = problems;
  }

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    if (LoginStart.PATH.equals(request.getRequestURI())) {
      if (limits.login(request.getRemoteAddr()).isPositive()) {
        metrics.counter(LoginPages.METRIC, "result", "limited").increment();
        response.sendRedirect(LoginStart.page("limited", ReturnPath.askedBy(request)));
        return;
      }
    } else {
      HttpSession session = request.getSession(false);
      Duration wait = session == null ? Duration.ZERO : limits.request(session.getId());
      if (wait.isPositive()) {
        response.setHeader(
            HttpHeaders.RETRY_AFTER, Long.toString(Math.ceilDiv(wait.toMillis(), 1000)));
        problems.resolveException(
            request,
            response,
            null,
            Problems.refusal(
                HttpStatus.TOO_MANY_REQUESTS,
                "too-many-requests",
                "These are too many requests in a short time. Wait a moment and try again."));
        return;
      }
    }
    chain.doFilter(request, response);
  }
}
