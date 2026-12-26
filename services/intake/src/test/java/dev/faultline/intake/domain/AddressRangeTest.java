package dev.faultline.intake.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class AddressRangeTest {

  @ParameterizedTest
  @CsvSource({
    "10.211.7.0/25, 10.211.7.0/25",
    "' 10.0.0.0/8 ', 10.0.0.0/8",
    "10.211.7.20/32, 10.211.7.20/32",
    "2001:DB8:0:0:0:0:0:0/32, 2001:db8::/32",
    "2001:db8::1/128, 2001:db8::1/128"
  })
  void rangeIsReadAndWrittenInOneForm(String text, String shown) {
    assertThat(range(text)).hasToString(shown);
    assertThat(range(shown)).isEqualTo(range(text));
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "",
        "/",
        "10.211.7.0",
        "10.211.7.1/25",
        "10.211.7.0/33",
        "10.0.0.0/7",
        "0.0.0.0/0",
        "10.1/16",
        "010.0.0.0/8",
        "10.0.0.0/-8",
        "10.0.0.0/8/8",
        "10.0.0.0/255.0.0.0",
        "2001:db8::1/64",
        "2001:db8::/129",
        "router.example/24",
        "fe80::1%eth0/128"
      })
  void whatIsNoRangeIsRefused(String text) {
    assertThat(AddressRange.of(text)).isEmpty();
  }

  @ParameterizedTest
  @CsvSource({
    "10.211.7.0/25, 10.211.7.127, true",
    "10.211.7.0/25, 10.211.7.128, false",
    "10.211.7.20/32, 10.211.7.20, true",
    "10.211.7.20/32, 10.211.7.21, false",
    "10.0.0.0/8, 10.255.255.255, true",
    "10.0.0.0/8, 11.0.0.0, false",
    "2001:db8::/33, 2001:db8:7fff::1, true",
    "2001:db8::/33, 2001:db8:8000::1, false",
    "10.0.0.0/8, 2001:db8::1, false",
    "10.0.0.0/8, nobody, false"
  })
  void rangeKnowsItsAddresses(String range, String address, boolean isInside) {
    assertThat(range(range).contains(address)).isEqualTo(isInside);
  }

  @ParameterizedTest
  @CsvSource({
    "10.0.0.0/8, 10.211.7.0/25, true",
    "10.211.7.0/25, 10.211.7.128/25, false",
    "10.211.7.0/25, 10.211.7.0/25, true",
    "10.0.0.0/8, 2001:db8::/32, false"
  })
  void overlapIsSeenFromBothSides(String one, String other, boolean overlap) {
    assertThat(range(one).overlaps(range(other))).isEqualTo(overlap);
    assertThat(range(other).overlaps(range(one))).isEqualTo(overlap);
  }

  @Test
  void tagFollowsTheContentAndNotTheOrder() {
    List<AddressRange> ranges = List.of(range("10.0.0.0/8"), range("11.0.0.0/8"));

    assertThat(AddressRange.tag(ranges))
        .isEqualTo(AddressRange.tag(ranges.reversed()))
        .isNotEqualTo(AddressRange.tag(List.of(range("10.0.0.0/8"))))
        .isBetween(0, 999_999_999);
    assertThat(AddressRange.tag(List.of())).isZero();
  }

  @Test
  void addressHasOneForm() {
    assertThat(AddressRange.canonical(" 2001:DB8::0:1 ")).contains("2001:db8::1");
    assertThat(AddressRange.canonical("::ffff:10.0.0.1")).contains("10.0.0.1");
    assertThat(AddressRange.canonical("10.0.0.1/32")).isEmpty();
  }

  private static AddressRange range(String text) {
    return AddressRange.of(text).orElseThrow();
  }
}
