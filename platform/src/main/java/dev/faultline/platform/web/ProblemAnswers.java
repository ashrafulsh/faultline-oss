package dev.faultline.platform.web;

import java.util.Objects;
import org.apache.tomcat.util.http.InvalidParameterException;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.TypeMismatchException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

@RestControllerAdvice
class ProblemAnswers extends ResponseEntityExceptionHandler {

  @ExceptionHandler(InvalidParameterException.class)
  ProblemDetail queryUnreadable() {
    return Problems.of(
        HttpStatus.BAD_REQUEST, "validation", "The query has a part that cannot be read.");
  }

  @Override
  protected ResponseEntity<Object> handleTypeMismatch(
      TypeMismatchException mismatch,
      HttpHeaders headers,
      HttpStatusCode status,
      WebRequest request) {
    String name = Objects.requireNonNullElse(mismatch.getPropertyName(), "value");
    ProblemDetail problem =
        Problems.invalid("/" + name, name + " does not have the right form").getBody();
    return createResponseEntity(problem, headers, status, request);
  }

  @Override
  protected ResponseEntity<Object> createResponseEntity(
      @Nullable Object body, HttpHeaders headers, HttpStatusCode status, WebRequest request) {
    if (body instanceof ProblemDetail problem && !hasCode(problem)) {
      Problems.classify(problem, Problems.codeOf(status));
    }
    return super.createResponseEntity(body, headers, status, request);
  }

  private static boolean hasCode(ProblemDetail problem) {
    return problem.getProperties() != null && problem.getProperties().containsKey("code");
  }
}
