package dev.faultline.intake.domain;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Random;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

class SyslogLineTest {

  private static final Instant RECEIVED = Instant.parse("2027-01-01T00:00:05Z");
  private static final String[] PIECES = {
    "<34>",
    "<",
    ">",
    "1 ",
    "<34>1 ",
    "2027-01-01T00:00:00Z ",
    "9999-99-99T99:99:99Z ",
    "- ",
    "[",
    "]",
    "\"",
    "\\",
    "=",
    " ",
    "a",
    "Jan  1 00:00:00 ",
    "Feb 29 23:59:60 ",
    "host ",
    "app[1]: ",
    "\uFEFF",
    "\u0000",
    "\u001B[31m",
    "\n",
    "\uD83D\uDE00",
    "x@y z=\"1\""
  };

  record Example(String line, @Nullable Instant time, Syslog syslog) {}

  static List<Example> examples() throws IOException {
    try (InputStream file = SyslogLineTest.class.getResourceAsStream("/syslog-lines.json")) {
      return JsonMapper.shared().readValue(file, new TypeReference<>() {});
    }
  }

  @ParameterizedTest
  @MethodSource("examples")
  void f09T01_lineGivesExactlyTheseFields(Example example) {
    SyslogLine line = SyslogLine.parse(example.line());

    assertThat(line.content()).isEqualTo(example.syslog());
    assertThat(line.time(RECEIVED, ZoneOffset.UTC)).isEqualTo(example.time());
  }

  @ParameterizedTest
  @CsvSource({
    "Dec 31 23:59:58, UTC, 2027-01-01T00:00:05Z, 2026-12-31T23:59:58Z",
    "Jan  1 00:00:03, UTC, 2026-12-31T23:59:58Z, 2027-01-01T00:00:03Z",
    "Jan  1 02:00:03, Asia/Dhaka, 2026-12-31T20:00:05Z, 2026-12-31T20:00:03Z",
    "Dec 31 18:59:58, America/New_York, 2027-01-01T00:00:05Z, 2026-12-31T23:59:58Z",
    "Feb 29 12:00:00, UTC, 2028-03-01T00:00:00Z, 2028-02-29T12:00:00Z",
    "Jul 10 12:00:00, UTC, 2027-07-10T12:00:01Z, 2027-07-10T12:00:00Z"
  })
  void f09T02_yearIsTheOneNearestToTheReceipt(
      String stamp, ZoneId zone, Instant received, Instant wanted) {
    assertThat(SyslogLine.parse("<34>" + stamp + " demo app: hello").time(received, zone))
        .isEqualTo(wanted);
  }

  @Test
  void dayThatNoNearYearHasGivesNoTime() {
    assertThat(
            SyslogLine.parse("<34>Feb 29 12:00:00 demo app: hello")
                .time(Instant.parse("2101-06-01T00:00:00Z"), ZoneOffset.UTC))
        .isNull();
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "+12027-01-01T00:00:00Z",
        "2027-01-01",
        "2027-01-01T00:00:00",
        "2027-13-01T00:00:00Z",
        "2027-01-01T00:00:60Z",
        "9999-12-31T23:59:59-18:00",
        "0000-01-01T00:00:00+18:00"
      })
  void timeThatIsNoneIsLeftOut(String stamp) {
    SyslogLine line = SyslogLine.parse("<34>1 " + stamp + " demo app - - - hello");

    assertThat(line.time(RECEIVED, ZoneOffset.UTC)).isNull();
    assertThat(line.content().parse()).isEqualTo(Syslog.Parse.PARTIAL);
    assertThat(line.content().host()).isEqualTo("demo");
  }

  @Test
  void f09T07_noLineOf50000IsLostOrBreaksTheParser() {
    Random random = new Random(9);

    Stream.generate(() -> made(random)).limit(50_000).forEach(SyslogLineTest::isRead);
  }

  private static void isRead(String text) {
    SyslogLine line = SyslogLine.parse(text);
    Syslog content = line.content();
    Instant time = line.time(RECEIVED, ZoneOffset.UTC);

    assertThat(content.facility()).as(text).isBetween(0, 23);
    assertThat(content.severity()).as(text).isBetween(0, 7);
    assertThat(content.text()).as(text).isNotNull();
    assertThat(text).contains(content.text());
    if (content.parse() == Syslog.Parse.PARTIAL && content.host() == null) {
      assertThat(text).endsWith(content.text());
    }
    if (time != null) {
      assertThat(time).as(text).isBefore("9999-12-31T23:59:59Z");
    }
  }

  private static String made(Random random) {
    StringBuilder line = new StringBuilder(random.nextInt(4) == 0 ? "" : "<34>");
    int parts = random.nextInt(30);
    for (int part = 0; part < parts; part++) {
      if (random.nextInt(8) == 0) {
        byte[] noise = new byte[random.nextInt(12)];
        random.nextBytes(noise);
        line.append(new String(noise, UTF_8));
      } else {
        line.append(PIECES[random.nextInt(PIECES.length)]);
      }
    }
    return line.toString();
  }
}
