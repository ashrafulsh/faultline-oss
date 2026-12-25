package dev.faultline.platform.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

class WholeNumbersTest {

  record Numbers(@Nullable Integer small, @Nullable Long large) {}

  private final JsonMapper json =
      JsonMapper.builder()
          .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
          .addModule(new WholeNumbers())
          .build();

  @Test
  void f04_wholeNumberMayBeWrittenWithAPoint() {
    assertThat(json.readValue("{\"small\": 5.0, \"large\": 4.238e3}", Numbers.class))
        .isEqualTo(new Numbers(5, 4238L));
    assertThat(json.readValue("{\"small\": 5, \"large\": null}", Numbers.class))
        .isEqualTo(new Numbers(5, null));
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "{\"small\": 5.5}",
        "{\"small\": \"\"}",
        "{\"large\": \"5\"}",
        "{\"large\": true}",
        "{\"large\": [5]}",
        "{\"large\": 0.5}",
        "{\"small\": 2147483648.0}",
        "{\"small\": 2147483648}",
        "{\"large\": 1e999999999}",
        "{\"large\": 1e-999999999}"
      })
  void f04_numberThatWouldChangeIsRefused(String body) {
    assertThatThrownBy(() -> json.readValue(body, Numbers.class))
        .isInstanceOf(JacksonException.class);
  }
}
