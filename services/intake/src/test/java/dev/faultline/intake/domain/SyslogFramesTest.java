package dev.faultline.intake.domain;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.faultline.intake.domain.SyslogFrames.BadFrame;
import java.io.ByteArrayInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class SyslogFramesTest {

  @Test
  void framesFollowEachOtherWithoutABorder() throws IOException {
    assertThat(read("5 hello11 with\nbreak\u00001 x"))
        .containsExactly("hello", "with\nbreak\u0000", "x");
    assertThat(read("")).isEmpty();
    assertThat(read("2 ä")).containsExactly("ä");
  }

  @Test
  void frameHasRoomFor8192BytesAndNoMore() throws IOException {
    assertThat(read("8192 " + "x".repeat(8_192)).getFirst()).hasSize(8_192);
    assertThatThrownBy(() -> read("8193 " + "x".repeat(8_193))).isInstanceOf(BadFrame.class);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "999999999 x",
        "0 ",
        "05 hello",
        "-1 x",
        " 5 hello",
        "5hello",
        "<34>1",
        "5\thello"
      })
  void lengthThatIsNoneEndsTheReading(String bytes) {
    assertThatThrownBy(() -> read(bytes)).isInstanceOf(BadFrame.class);
  }

  @ParameterizedTest
  @ValueSource(strings = {"5 hell", "5 ", "5", "81"})
  void frameThatStopsInTheMiddleIsNoFrame(String bytes) {
    assertThatThrownBy(() -> read(bytes))
        .isInstanceOf(EOFException.class)
        .isNotInstanceOf(BadFrame.class);
  }

  private static List<String> read(String bytes) throws IOException {
    SyslogFrames frames = new SyslogFrames(new ByteArrayInputStream(bytes.getBytes(UTF_8)));
    List<String> all = new ArrayList<>();
    while (frames.hasNext()) {
      all.add(new String(frames.next(), UTF_8));
    }
    return all;
  }
}
