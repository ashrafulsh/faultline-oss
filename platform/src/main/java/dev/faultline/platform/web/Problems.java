package dev.faultline.platform.web;

import java.net.URI;
import java.util.List;
import java.util.Locale;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.web.ErrorResponseException;

public final class Problems {

  private static final String TYPES = "https://faultline.dev/problems/";

  private Problems() {}

  public record FieldError(String pointer, String detail) {}

  public static ProblemDetail of(HttpStatus status, String code, String detail) {
    ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
    classify(problem, code);
    return problem;
  }

  static void classify(ProblemDetail problem, String code) {
    problem.setType(URI.create(TYPES + code));
    problem.setProperty("code", code);
  }

  static String codeOf(HttpStatusCode status) {
    if (status.isSameCodeAs(HttpStatus.BAD_REQUEST)) {
      return "validation";
    }
    HttpStatus known = HttpStatus.resolve(status.value());
    return known == null
        ? "http-" + status.value()
        : known.name().toLowerCase(Locale.ROOT).replace('_', '-');
  }

  public static ErrorResponseException refusal(HttpStatus status, String code, String detail) {
    return new ErrorResponseException(status, of(status, code, detail), null);
  }

  public static ErrorResponseException invalid(String pointer, String detail) {
    ProblemDetail problem = of(HttpStatus.BAD_REQUEST, "validation", detail);
    problem.setProperty("errors", List.of(new FieldError(pointer, detail)));
    return new ErrorResponseException(HttpStatus.BAD_REQUEST, problem, null);
  }
}
