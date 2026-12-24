package dev.faultline.intake.domain;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class RawTextTest {

  @ParameterizedTest
  @ValueSource(ints = {1, 8_191, 8_192})
  void f00T01_datagramUpToTheLimitIsKeptWhole(int length) {
    assertThat(read("a".repeat(length))).isEqualTo(new RawText("a".repeat(length), false));
  }

  @Test
  void f00T01_oneByteTooManyIsCutAndMarked() {
    assertThat(read("a".repeat(8_193))).isEqualTo(new RawText("a".repeat(8_192), true));
  }

  @ParameterizedTest
  @ValueSource(strings = {"é", "€", "😀"})
  void f00T01_cutFallsOnACharacterBorder(String character) {
    int bytes = character.getBytes(UTF_8).length;
    for (int before = 8_192 - bytes + 1; before < 8_192; before++) {
      assertThat(read("a".repeat(before) + character + "tail"))
          .isEqualTo(new RawText("a".repeat(before), true));
    }
    assertThat(read("a".repeat(8_192 - bytes) + character + "tail"))
        .isEqualTo(new RawText("a".repeat(8_192 - bytes) + character, true));
  }

  @Test
  void f00T01_emptyDatagramIsIgnored() {
    assertThat(RawText.from(new byte[10], 0)).isEmpty();
  }

  @Test
  void onlyTheReceivedBytesAreRead() {
    assertThat(RawText.from("hello, old rest".getBytes(UTF_8), 5))
        .contains(new RawText("hello", false));
  }

  @Test
  void nulBecomesTheReplacementCharacterBecausePostgresRefusesIt() {
    assertThat(read("a\u0000b").text()).isEqualTo("a\uFFFDb");
  }

  @Test
  void bytesThatAreNoTextStayInsideTheLimit() {
    byte[] garbage = new byte[8_193];
    Arrays.fill(garbage, (byte) 0x80);

    assertThat(RawText.from(garbage, garbage.length).orElseThrow().text())
        .isEqualTo("\uFFFD".repeat(8_192));
  }

  private static RawText read(String text) {
    byte[] bytes = text.getBytes(UTF_8);
    return RawText.from(bytes, bytes.length).orElseThrow();
  }
}
