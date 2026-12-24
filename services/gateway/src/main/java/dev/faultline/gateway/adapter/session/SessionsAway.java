package dev.faultline.gateway.adapter.session;

import io.micrometer.core.instrument.MeterRegistry;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.servlet.HandlerExceptionResolver;

@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 3)
class SessionsAway extends OncePerRequestFilter {

  private static final Logger LOG = LoggerFactory.getLogger(SessionsAway.class);

  private final HandlerExceptionResolver problems;
  private final MeterRegistry metrics;

  SessionsAway(
      @Qualifier("handlerExceptionResolver") HandlerExceptionResolver problems,
      MeterRegistry metrics) {
    this.problems = problems;
    this.metrics = metrics;
  }

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    try {
      chain.doFilter(request, response);
    } catch (DataAccessException outage) {
      if (response.isCommitted()) {
        throw outage;
      }
      LOG.warn("the session store does not answer: {}", outage.getMessage());
      response.resetBuffer();
      if (request.getRequestURI().startsWith(LoginStart.PATH)) {
        metrics.counter(LoginPages.METRIC, "result", "away").increment();
        response.sendRedirect(LoginStart.page("away", ReturnPath.askedBy(request)));
      } else {
        problems.resolveException(request, response, null, AccessTokens.away());
      }
    }
  }
}
