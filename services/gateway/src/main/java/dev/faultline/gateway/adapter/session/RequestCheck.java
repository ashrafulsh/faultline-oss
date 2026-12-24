package dev.faultline.gateway.adapter.session;

import dev.faultline.platform.web.Problems;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.web.ErrorResponseException;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.servlet.HandlerExceptionResolver;

final class RequestCheck extends OncePerRequestFilter {

  private static final long LONGEST_BODY = 1024L * 1024;

  private final HandlerExceptionResolver problems;

  RequestCheck(HandlerExceptionResolver problems) {
    this.problems = problems;
  }

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    ErrorResponseException refusal = refusal(request);
    if (refusal == null) {
      chain.doFilter(request, response);
    } else {
      problems.resolveException(request, response, null, refusal);
    }
  }

  private static @Nullable ErrorResponseException refusal(HttpServletRequest request) {
    if (BrowserSecurity.hasTheCookie(request)
        && request.getHeader(HttpHeaders.AUTHORIZATION) != null) {
      return Problems.refusal(
          HttpStatus.BAD_REQUEST,
          "two-sign-ins",
          "Send the session cookie or an Authorization header, not both.");
    }
    if (request.getContentLengthLong() > LONGEST_BODY) {
      return Problems.refusal(
          HttpStatus.CONTENT_TOO_LARGE, "content-too-large", "A request may carry 1 MiB at most.");
    }
    if (request.getHeader(HttpHeaders.TRANSFER_ENCODING) != null) {
      return Problems.refusal(
          HttpStatus.LENGTH_REQUIRED,
          "length-required",
          "The request must say how long its body is.");
    }
    String use = request.getHeader("Sec-Fetch-Dest");
    return LoginStart.PATH.equals(request.getRequestURI()) && use != null && !use.equals("document")
        ? foreign()
        : null;
  }

  static ErrorResponseException foreign() {
    return Problems.refusal(
        HttpStatus.FORBIDDEN,
        "csrf",
        "This request did not come from an open Faultline page. Load the page again.");
  }
}
