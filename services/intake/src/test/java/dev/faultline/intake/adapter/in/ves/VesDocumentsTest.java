package dev.faultline.intake.adapter.in.ves;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import dev.faultline.intake.VesMessages;
import dev.faultline.intake.adapter.in.ves.VesDocuments.Refused;
import dev.faultline.intake.domain.VesEvent;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

class VesDocumentsTest {

  private static final JsonMapper JSON = JsonMapper.shared();

  private final VesDocuments documents = new VesDocuments();

  @Test
  void eventKeepsItsWholeContent() throws Refused {
    ObjectNode sent = VesMessages.fault();

    VesEvent event = documents.read(bytes(VesMessages.single(sent)), false).getFirst();

    assertThat(event.id()).isEqualTo(sent.get("commonEventHeader").get("eventId").asString());
    assertThat(event.sequence()).isEqualTo(3);
    assertThat(event.time()).isEqualTo(Instant.parse("2027-01-01T00:00:00.000001Z"));
    assertThat(JSON.<ObjectNode>valueToTree(event.content())).isEqualTo(sent);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "fault",
        "heartbeat",
        "measurement",
        "mobileFlow",
        "notification",
        "other",
        "perf3gpp",
        "pnfRegistration",
        "sipSignaling",
        "stateChange",
        "stndDefined",
        "syslog",
        "thresholdCrossingAlert",
        "voiceQuality"
      })
  void eachDomainOfTheSchemaIsTaken(String domain) throws Refused {
    assertThat(documents.read(bytes(VesMessages.single(VesMessages.of(domain))), false)).hasSize(1);
  }

  @Test
  void amountsAreNotRounded() throws Refused {
    String amount = "0.1234567890123456789012345";
    String body =
        """
        {"event":{"commonEventHeader":%s,"measurementFields":{"measurementFieldsVersion":"4.0",
        "measurementInterval":%s}}}"""
            .formatted(VesMessages.of("measurement").get("commonEventHeader"), amount);

    VesEvent event = documents.read(bytes(body), false).getFirst();

    assertThat(((Map<?, ?>) event.content().get("measurementFields")).get("measurementInterval"))
        .isEqualTo(new BigDecimal(amount));
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      textBlock =
          """
          sequence          | 1.5          | sequence: number found, integer expected
          sequence          | -1           | whole number
          sequence          | 9223372036854775808 | whole number
          sequence          | "3"          | sequence
          lastEpochMicrosec | -1           | whole number
          lastEpochMicrosec | 1.5          | whole number
          lastEpochMicrosec | 1E1000000000 | whole number
          lastEpochMicrosec | 1E-1000000000| whole number
          lastEpochMicrosec | 253402300800000000 | year 10000
          eventId           | 7            | eventId
          domain            | "weather"    | domain
          """)
  void badHeaderIsRefusedWithItsField(String field, String value, String text) {
    String body =
        VesMessages.single(VesMessages.fault())
            .replaceFirst("\"" + field + "\":(\"[^\"]*\"|\\d+)", "\"" + field + "\":" + value);

    assertTimeoutPreemptively(Duration.ofSeconds(5), () -> refused(400, body, false, text));
  }

  @Test
  void wholeTimeMayBeWrittenAsADecimal() throws Refused {
    String body =
        VesMessages.single(VesMessages.fault()).replace("1798761600000001", "1.798761600000001E15");

    assertThat(documents.read(bytes(body), false).getFirst().time())
        .isEqualTo(Instant.parse("2027-01-01T00:00:00.000001Z"));
  }

  @Test
  void bodyHasExactlyTheFieldOfItsAddress() {
    String single = VesMessages.single(VesMessages.fault());
    String batch = VesMessages.batch(List.of(VesMessages.fault()));

    refused(400, single, true, "eventList");
    refused(400, batch, false, "one field event");
    refused(400, "{}", false, "one field event");
    refused(400, "[]", false, "one field event");
    refused(400, "7", false, "one field event");
    refused(400, "", false, "one field event");
    refused(400, single.replaceFirst("\\{", "{\"more\":1,"), false, "one field event");
    refused(400, single + "{}", false, "not good JSON");
    refused(400, single.replaceFirst("\\{", "{\"event\":1,"), false, "not good JSON");
    refused(400, "{\"event\":", false, "not good JSON");
    refused(400, "{\"event\":null}", false, "event");
    refused(400, "{\"eventList\":{\"a\":1}}", true, "eventList");
  }

  @Test
  void f09T05_batchHas1To100Events() throws Refused {
    refused(400, VesMessages.batch(List.of()), true, "1 to 100");
    assertThat(documents.read(bytes(VesMessages.batch(times(100))), true)).hasSize(100);
    refused(400, VesMessages.batch(times(101)), true, "1 to 100");
  }

  @Test
  void f09T05_twentyLevelsAreReadAndTwentyOneAreNot() {
    refused(400, "{\"event\":" + "[".repeat(19) + "]".repeat(19) + "}", false, "/event");
    refused(400, "{\"event\":" + "[".repeat(20) + "]".repeat(20) + "}", false, "not good JSON");
  }

  @Test
  void eventThatKafkaWouldNotTakeIsTooLarge() throws Refused {
    ObjectNode event = VesMessages.fault();
    event.withObject("faultFields").put("specificProblem", "x".repeat(890 * 1024));
    assertThat(documents.read(bytes(VesMessages.single(event)), false)).hasSize(1);

    event.withObject("faultFields").put("specificProblem", "x".repeat(900 * 1024));
    refused(413, VesMessages.single(event), false, "900 KiB");
  }

  @Test
  void idThatWouldFillTheMessageTwiceIsRefused() throws Refused {
    ObjectNode event = VesMessages.fault();
    event.withObject("commonEventHeader").put("eventId", "i".repeat(1_024));
    assertThat(documents.read(bytes(VesMessages.single(event)), false)).hasSize(1);

    event.withObject("commonEventHeader").put("eventId", "i".repeat(1_025));
    refused(400, VesMessages.single(event), false, "eventId may have 1024 characters");
  }

  @Test
  void manyFaultsMakeAShortAnswer() {
    ObjectNode event = VesMessages.fault();
    event.withObject("faultFields").put("y".repeat(5_000), 1);

    assertThatExceptionOfType(Refused.class)
        .isThrownBy(() -> documents.read(bytes(VesMessages.single(event)), false))
        .satisfies(refused -> assertThat(refused.text()).hasSizeLessThanOrEqualTo(300));
  }

  private void refused(int code, String body, boolean isBatch, String text) {
    assertThatExceptionOfType(Refused.class)
        .isThrownBy(() -> documents.read(bytes(body), isBatch))
        .satisfies(
            refused -> {
              assertThat(refused.code()).isEqualTo(code);
              assertThat(refused.text()).contains(text);
            });
  }

  private static List<ObjectNode> times(int count) {
    return Collections.nCopies(count, VesMessages.fault());
  }

  private static byte[] bytes(String body) {
    return body.getBytes(UTF_8);
  }
}
