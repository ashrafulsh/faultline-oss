package dev.faultline.platform.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.DateTimeException;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class MomentsTest {

  @ParameterizedTest
  @CsvSource({
    "2027-01-01T00:00:00Z, 2027-01-01T00:00:00Z",
    "2027-01-01T00:00:00.123Z, 2027-01-01T00:00:00.123Z",
    "2027-01-01T06:00:00+06:00, 2027-01-01T00:00:00Z",
    "2027-01-01T20:04:00+20:04, 2027-01-01T00:00:00Z",
    "2026-12-31T00:01:00-23:59, 2027-01-01T00:00:00Z"
  })
  void everyOffsetOfTheStandardIsUnderstood(String text, String moment) {
    assertThat(Moments.parse(text)).isEqualTo(Instant.parse(moment));
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "today",
        "2027-01-01T00:00:00",
        "2027-02-30T00:00:00Z",
        "2027-01-01T00:00:00+24:00",
        "2027-01-01T00:00:00+01:60"
      })
  void whatIsNoMomentIsRefused(String text) {
    assertThatThrownBy(() -> Moments.parse(text)).isInstanceOf(DateTimeException.class);
  }

  @Test
  void onlyMomentsAreRead() {
    assertThat(new Moments().getFieldTypes()).containsExactly(Instant.class);
  }
}
