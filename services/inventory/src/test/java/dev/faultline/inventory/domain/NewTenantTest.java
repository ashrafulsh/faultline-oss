package dev.faultline.inventory.domain;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class NewTenantTest {

  private static final String ZONE = "Europe/Copenhagen";

  @ParameterizedTest
  @ValueSource(strings = {"abc", "demo-three", "a23456789012345678901234567890b"})
  void shortNameOf3To31SmallLettersDigitsAndDashesIsGood(String slug) {
    assertThat(NewTenant.of(slug, "Demo", ZONE).faults()).isEmpty();
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "",
        "ab",
        "a234567890123456789012345678901x",
        "Demo",
        "3demo",
        "-demo",
        "de mo",
        "demo\n",
        "démo"
      })
  void anyOtherShortNameIsRefused(String slug) {
    assertThat(NewTenant.of(slug, "Demo", ZONE).faults()).containsOnlyKeys("slug");
  }

  @Test
  void nameHas2To80CharactersInOneLine() {
    assertThat(NewTenant.of("demo", "Ab", ZONE).faults()).isEmpty();
    assertThat(NewTenant.of("demo", "\uD83D\uDCE1".repeat(80), ZONE).faults()).isEmpty();
    assertThat(NewTenant.of("demo", "  Demo Three ", ZONE).name()).isEqualTo("Demo Three");
    for (String name :
        new String[] {null, "", " A ", "x".repeat(81), "two\nlines", "nul\u0000inside"}) {
      assertThat(NewTenant.of("demo", name, ZONE).faults()).as(name).containsOnlyKeys("name");
    }
  }

  @ParameterizedTest
  @ValueSource(strings = {"UTC", "Asia/Dhaka", "America/Argentina/Ushuaia"})
  void zoneIsAPlaceOrUtc(String zone) {
    assertThat(NewTenant.of("demo", "Demo", zone).faults()).isEmpty();
    assertThat(Zones.all()).contains(zone);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {"", "Mars/Olympus", "+02:00", "SystemV/EST5", "Etc/GMT+1", "europe/copenhagen"})
  void anyOtherZoneIsRefused(String zone) {
    assertThat(NewTenant.of("demo", "Demo", zone).faults()).containsOnlyKeys("zone");
    assertThat(Zones.all()).doesNotContain(zone).isSorted();
  }

  @Test
  void everyFaultIsNamed() {
    assertThat(NewTenant.of(null, null, null).faults()).containsOnlyKeys("slug", "name", "zone");
  }
}
