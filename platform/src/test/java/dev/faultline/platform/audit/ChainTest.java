package dev.faultline.platform.audit;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ChainTest {

  @Test
  void f04T01_twoEntriesHaveTheHashesOfThePlan() {
    Map<String, Object> first = new LinkedHashMap<>();
    first.put("seq", 1);
    first.put("action", "alarm.ack");

    String hash = Chain.next(Chain.START, first);
    assertThat(hash).isEqualTo("a06974037f8939d5b0f6fb5b15b4d003f78e5cee7410d2feb29222e6228b0bd9");
    assertThat(Chain.next(hash, Map.of("action", "alarm.clear", "seq", 2)))
        .isEqualTo("86a6d8507431f978822ec5967a31f733a74f5f6eae7ed4ee7fd642be9fd01598");
  }

  @Test
  void sameFieldsInAnotherOrderHaveTheSameHash() {
    assertThat(hash("{\"b\":{\"y\":1.50,\"x\":null},\"a\":\"é\"}"))
        .isEqualTo(hash("{\"a\":\"é\",\"b\":{\"x\":null,\"y\":1.50}}"))
        .isNotEqualTo(hash("{\"a\":\"é\",\"b\":{\"y\":1.50}}"));
  }

  @Test
  void largeNumbersKeepEveryDigit() {
    assertThat(hash("{\"a\":12345678901234567890.12345678901234567890}"))
        .isNotEqualTo(hash("{\"a\":12345678901234567890.12345678901234567891}"));
  }

  private static String hash(String row) {
    return Chain.next(Chain.START, Chain.fields(row));
  }
}
