package dev.faultline.gateway.adapter.session;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ReturnPathTest {

  @ParameterizedTest
  @ValueSource(strings = {"/", "/a", "/noc/alarms?severity=critical&page=2", "/events#newest"})
  void f02T01_pageOfTheProductIsKept(String asked) {
    assertThat(ReturnPath.of(asked)).isEqualTo(asked);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "",
        "a",
        "//evil.example",
        "https://evil.example",
        "/\\evil.example",
        "/a\\b",
        "/\t/evil.example",
        "/a\r\nSet-Cookie: x=y",
        "/login?returnTo=/login",
        "/logout",
        "/sign-in/failed",
        "/größe"
      })
  void f02T01_anythingElseLeadsToTheFirstPage(String asked) {
    assertThat(ReturnPath.of(asked)).isEqualTo("/");
  }

  @Test
  void f02T01_missingAndEndlessAddressLeadToTheFirstPage() {
    assertThat(ReturnPath.of(null)).isEqualTo("/");
    assertThat(ReturnPath.of("/" + "a".repeat(1001))).isEqualTo("/");
  }
}
