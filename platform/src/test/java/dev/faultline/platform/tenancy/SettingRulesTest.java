package dev.faultline.platform.tenancy;

import static org.assertj.core.api.Assertions.assertThat;

import dev.faultline.platform.tenancy.SettingRules.Setting;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class SettingRulesTest {

  @Test
  void defaultsAreInsideTheirOwnLimits() {
    Map<String, Object> defaults = new HashMap<>();
    SettingRules.all().forEach(setting -> defaults.put(setting.key(), setting.standard()));

    assertThat(SettingRules.faults(defaults)).isEmpty();
    assertThat(SettingRules.all())
        .extracting(Setting::key)
        .doesNotHaveDuplicates()
        .contains("allowLegacySnmp", "autoTicketAfterSeconds");
  }

  @ParameterizedTest
  @CsvSource({"59, 1", "60, 0", "3600, 0", "3601, 1"})
  void limitsBelongToTheGoodValues(int value, int faults) {
    assertThat(SettingRules.faults(Map.of("autoTicketAfterSeconds", value))).hasSize(faults);
  }

  @Test
  void valueThatEqualsItsDefaultIsNoChoice() {
    assertThat(SettingRules.withoutDefaults(Map.of("autoTicket", true, "pagingHoldSeconds", 20)))
        .containsExactly(Map.entry("pagingHoldSeconds", 20));
  }

  @Test
  void anotherKindOfValueIsRefused() {
    Map<String, Object> wrong = new HashMap<>();
    wrong.put("autoTicket", 1);
    wrong.put("autoTicketAfterSeconds", 90.0);
    wrong.put("pagingHoldSeconds", 5_000_000_000L);
    wrong.put("allowLegacySnmp", null);
    wrong.put("colour", "green");

    assertThat(SettingRules.faults(wrong)).containsOnlyKeys(wrong.keySet());
  }
}
