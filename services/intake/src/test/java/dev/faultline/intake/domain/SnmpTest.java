package dev.faultline.intake.domain;

import static org.assertj.core.api.Assertions.assertThat;

import dev.faultline.intake.domain.Snmp.Cut;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;

class SnmpTest {

  private static final String LINK_DOWN = "1.3.6.1.6.3.1.1.5.3";

  @Test
  void f08T06_ofTwoHundredVarbindsTheFirst64AreKept() {
    List<Varbind> all = varbinds(200, "7");

    Cut cut = Snmp.cut(LINK_DOWN, all);

    assertThat(cut.truncated()).isTrue();
    assertThat(cut.snmp().trapOid()).isEqualTo(LINK_DOWN);
    assertThat(cut.snmp().varbinds()).isEqualTo(all.subList(0, 64));
  }

  @Test
  void sixtyFourSmallVarbindsStayWhole() {
    Cut cut = Snmp.cut(LINK_DOWN, varbinds(64, "7"));

    assertThat(cut.truncated()).isFalse();
    assertThat(cut.snmp().varbinds()).hasSize(64);
  }

  @ParameterizedTest
  @ValueSource(strings = {"x", "é", "\"", "\n", "\\", "😀"})
  void whatIsWrittenHasAtMost32KiB(String character) {
    Cut cut = Snmp.cut(LINK_DOWN, varbinds(64, character.repeat(900)));

    byte[] written =
        JsonMapper.shared().writeValueAsString(cut.snmp()).getBytes(StandardCharsets.UTF_8);
    assertThat(cut.truncated()).isTrue();
    assertThat(cut.snmp().varbinds()).isNotEmpty();
    assertThat(written.length).isLessThanOrEqualTo(32 * 1024);
  }

  @Test
  void oneValueThatIsTooLongIsLeftOut() {
    Cut cut = Snmp.cut(LINK_DOWN, varbinds(1, "x".repeat(40_000)));

    assertThat(cut.truncated()).isTrue();
    assertThat(cut.snmp().varbinds()).isEmpty();
  }

  private static List<Varbind> varbinds(int count, String value) {
    return IntStream.range(0, count)
        .mapToObj(number -> new Varbind("1.3.6.1.4.1.32473.1." + number, "OctetString", value))
        .toList();
  }
}
