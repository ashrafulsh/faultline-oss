package dev.faultline.platform.web;

import static dev.faultline.platformtest.TestIdentity.VELDMARK;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpMethod;
import org.springframework.test.web.servlet.client.EntityExchangeResult;

class EtagIT extends WritesTest {

  @Test
  void f03T08_theSecondOfTwoEditorsIsRefused() {
    UUID id = note();

    EntityExchangeResult<String> first = change(HttpMethod.PATCH, id, "\"1\"");

    assertThat(first.getStatus().value()).isEqualTo(204);
    assertThat(first.getResponseHeaders().getETag()).isEqualTo("\"2\"");
    refused(change(HttpMethod.PATCH, id, "\"1\""), 412, "changed-meanwhile");
    assertThat(change(HttpMethod.PUT, id, "\"2\"").getStatus().value()).isEqualTo(204);
  }

  @ParameterizedTest
  @ValueSource(strings = {"PUT", "PATCH", "DELETE"})
  void f03T08_aChangeThatDoesNotSayWhatItSawIsRefused(String method) {
    refused(change(HttpMethod.valueOf(method), note(), null), 428, "if-match-missing");
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "*",
        "1",
        "W/\"1\"",
        "\"one\"",
        "\"1\", \"2\"",
        "\"-1\"",
        "\"\"",
        "\"99999999999\""
      })
  void f03T08_aVersionThatCannotBeReadIsNotTheCurrentOne(String match) {
    refused(change(HttpMethod.PATCH, note(), match), 412, "changed-meanwhile");
  }

  private UUID note() {
    UUID id = UUID.randomUUID();
    in(
        VELDMARK,
        () ->
            database
                .sql("insert into probe_note (id, tenant_id, text) values (?, ?, 'first')")
                .params(id, VELDMARK)
                .update());
    return id;
  }

  private EntityExchangeResult<String> change(HttpMethod method, UUID id, @Nullable String match) {
    return call(
        method,
        NOTES + "/" + id,
        SOMEBODY,
        "changed",
        headers -> {
          if (match != null) {
            headers.set("If-Match", match);
          }
        });
  }
}
