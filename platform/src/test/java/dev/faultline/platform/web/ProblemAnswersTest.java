package dev.faultline.platform.web;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.servlet.RequestDispatcher;
import java.sql.SQLException;
import org.apache.tomcat.util.http.InvalidParameterException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.UncategorizedSQLException;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

class ProblemAnswersTest {

  private final MockMvcTester client =
      MockMvcTester.create(
          MockMvcBuilders.standaloneSetup(new Probe(), new ErrorPage())
              .setControllerAdvice(new ProblemAnswers(), new DatabaseProblems())
              .build());

  @ParameterizedTest
  @CsvSource({
    "GET, /number?value=abc, 400, validation",
    "GET, /number, 400, validation",
    "GET, /number?value=0, 400, validation",
    "POST, /number?value=1, 405, method-not-allowed",
    "GET, /away, 503, database-unavailable",
    "GET, /locked?state=55P03, 503, busy",
    "GET, /busy, 409, changing-now",
    "GET, /unreadable, 400, validation",
    "GET, /error, 404, not-found"
  })
  void everyRefusalIsAProblemWithACode(String method, String uri, int status, String code) {
    assertThat(client.method(HttpMethod.valueOf(method)).uri(uri))
        .hasStatus(status)
        .hasContentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON)
        .bodyJson()
        .hasPathSatisfying("$.code", value -> assertThat(value).isEqualTo(code))
        .hasPathSatisfying(
            "$.type",
            value -> assertThat(value).isEqualTo("https://faultline.dev/problems/" + code));
  }

  @Test
  void otherFaultOfTheDatabaseIsNotCalledBusy() {
    assertThat(client.get().uri("/locked?state=XX000"))
        .failure()
        .hasCauseInstanceOf(UncategorizedSQLException.class);
  }

  @Test
  void requestThatNoControllerSawKeepsItsStatus() {
    assertThat(client.get().uri("/error").requestAttr(RequestDispatcher.ERROR_STATUS_CODE, 400))
        .hasStatus(400)
        .bodyJson()
        .extractingPath("$.code")
        .isEqualTo("validation");
  }

  @ParameterizedTest
  @ValueSource(strings = {"0", "abc"})
  void refusedFieldIsNamed(String value) {
    assertThat(client.get().uri("/number?value=" + value))
        .bodyJson()
        .extractingPath("$.errors[0].pointer")
        .isEqualTo("/value");
  }

  @RestController
  static class Probe {

    @GetMapping("/number")
    int number(@RequestParam int value) {
      if (value == 0) {
        throw Problems.invalid("/value", "value must not be 0");
      }
      return value;
    }

    @GetMapping("/away")
    int away() {
      throw new DataAccessResourceFailureException("no connection");
    }

    @GetMapping("/locked")
    int locked(@RequestParam String state) {
      throw new UncategorizedSQLException("change", null, new SQLException("refused", state));
    }

    @GetMapping("/unreadable")
    int unreadable() {
      throw new InvalidParameterException("a broken chunk", 400);
    }

    @GetMapping("/busy")
    int busy() {
      throw Problems.refusal(HttpStatus.CONFLICT, "changing-now", "Try again in a moment.");
    }
  }
}
