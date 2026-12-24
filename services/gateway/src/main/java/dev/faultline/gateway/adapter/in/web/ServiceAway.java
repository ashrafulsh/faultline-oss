package dev.faultline.gateway.adapter.in.web;

import dev.faultline.platform.web.Problems;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.client.ResourceAccessException;

@RestControllerAdvice
class ServiceAway {

  private static final Logger LOG = LoggerFactory.getLogger(ServiceAway.class);

  @ExceptionHandler
  ProblemDetail serviceUnavailable(ResourceAccessException outage) {
    LOG.warn(
        "a service behind the gateway does not answer: {}",
        outage.getMostSpecificCause().getClass().getSimpleName());
    return Problems.of(
        HttpStatus.SERVICE_UNAVAILABLE,
        "service-unavailable",
        "This part of Faultline does not answer. Try again in a moment.");
  }
}
