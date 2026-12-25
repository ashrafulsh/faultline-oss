package dev.faultline.gateway.adapter.session;

import dev.faultline.platform.web.Problems;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.web.ErrorResponseException;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.servlet.HandlerExceptionResolver;

final class RequestCheck extends OncePerRequestFilter {

  private static final long MEBIBYTE = 1024L * 1024;
  private static final long LARGEST_FILE = 10;
  private static final RequestMatcher FILES =
      PathPatternRequestMatcher.withDefaults()
          .matcher(HttpMethod.POST, "/api/inventory/v1/imports");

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
    long most = FILES.matches(request) ? LARGEST_FILE : 1;
    if (request.getContentLengthLong() > most * MEBIBYTE) {
      return Problems.refusal(
          HttpStatus.CONTENT_TOO_LARGE,
          "content-too-large",
          "This request may carry " + most + " MiB at most.");
    }
    if (request.getHeader(HttpHeaders.TRANSFER_ENCODING) != null) {
      return Problems.refusal(
          HttpStatus.LENGTH_REQUIRED,
          "length-required",
          "The request must say how long its body is.");
    }
    String use = request.getHeader("Sec-Fetch-Dest");
    return LoginStart.REQUEST.matches(request) && use != null && !use.equals("document")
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
