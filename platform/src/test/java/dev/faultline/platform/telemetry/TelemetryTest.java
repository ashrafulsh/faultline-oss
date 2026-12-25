package dev.faultline.platform.telemetry;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.data.SpanData;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureRestTestClient;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Bean;
import org.springframework.http.HttpMethod;
import org.springframework.http.ProblemDetail;
import org.springframework.test.web.servlet.client.RestTestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(
    webEnvironment = WebEnvironment.RANDOM_PORT,
    properties = {
      "spring.config.location=classpath:platform.yaml",
      "spring.application.name=doors",
      "faultline.traces.share=0"
    })
@AutoConfigureRestTestClient
@ExtendWith(OutputCaptureExtension.class)
class TelemetryTest {

  @TestConfiguration
  static class Capture {

    @Bean
    InMemorySpanExporter captured() {
      return InMemorySpanExporter.create();
    }
  }

  private static final Logger LOG = LoggerFactory.getLogger(TelemetryTest.class);
  private static final String KEPT_TRACE_END = "0000000000000000";

  @Autowired private RestTestClient client;
  @Autowired private InMemorySpanExporter exporter;
  @Autowired private SdkTracerProvider tracing;
  @Autowired private Traces traces;

  private final String marker = "Zq" + UUID.randomUUID();
  private final String trace = UUID.randomUUID().toString().replace("-", "");
  private final String parent = "00-" + trace + "-00f067aa0ba902b7-01";

  @Test
  void requestLeavesOneLineWithItsRouteAndTrace(CapturedOutput output) {
    client
        .get()
        .uri("/doors/{name}?q={q}", marker, marker)
        .header("traceparent", parent)
        .exchange()
        .expectBody(String.class)
        .isEqualTo(trace);

    JsonNode line = access(output);
    assertThat(line.path("msg").asString()).isEqualTo("GET /doors/{name} 200");
    assertThat(line.path("level").asString()).isEqualTo("INFO");
    assertThat(line.path("service").asString()).isEqualTo("doors");
    assertThat(line.path("status").asInt()).isEqualTo(200);
    assertThat(line.path("ms").isNumber()).isTrue();
    assertThat(Instant.parse(line.path("ts").asString())).isBeforeOrEqualTo(Instant.now());
    assertThat(output.getAll()).doesNotContain(marker);
  }

  @Test
  void f04T04_noSecretReachesALineOrASpan(CapturedOutput output) {
    Map<String, Object> login =
        Map.of("password", marker, "community", marker, "sessionToken", List.of(marker));
    try (var _ = MDC.putCloseable("traceId", trace)) {
      LOG.atInfo()
          .addKeyValue("event", "login.tried")
          .addKeyValue("community", marker)
          .log("tried {}\nand {}", login, "{\"msg\":\"forged\"}");
    }
    client
        .post()
        .uri("/logins")
        .header("traceparent", parent)
        .header("Authorization", "Bearer " + marker)
        .header("baggage", "token=" + marker)
        .header("tracestate", "x=" + marker)
        .body(login)
        .exchange()
        .expectStatus()
        .isOk();

    assertThat(access(output).path("status").asInt()).isEqualTo(200);
    assertThat(lines(output))
        .noneMatch(line -> line.path("msg").asString().equals("forged"))
        .filteredOn(line -> line.path("event").asString().equals("login.tried"))
        .singleElement()
        .satisfies(line -> assertThat(line.path("community").asString()).isEqualTo("***"));
    assertThat(output.getAll()).doesNotContain(marker);
  }

  @Test
  void f04T04_failureKeepsItsClassAndLosesItsSecret(CapturedOutput output) {
    client
        .get()
        .uri("/failures/{name}", marker)
        .header("traceparent", parent)
        .header("tracestate", "x=" + marker)
        .exchange()
        .expectStatus()
        .is5xxServerError();

    assertThat(access(output).path("status").asInt()).isEqualTo(500);
    assertThat(lines(output))
        .anySatisfy(
            line ->
                assertThat(line.path("error").asString())
                    .contains("IllegalStateException", "password=***"));
    assertThat(spans(trace))
        .isNotEmpty()
        .allSatisfy(span -> assertThat(span.toString()).doesNotContain(marker, "no way in"))
        .anySatisfy(span -> assertThat(span.toString()).contains("IllegalStateException"));
    assertThat(output.getAll()).doesNotContain(marker);
  }

  @Test
  void onlyErrorsAndTheShareAreSentAway() {
    client.get().uri("/doors/a").header("traceparent", parent).exchange();
    String kept = trace.substring(0, 15) + "1" + KEPT_TRACE_END;
    client
        .get()
        .uri("/failures/a")
        .header("traceparent", "00-" + kept + "-00f067aa0ba902b7-00")
        .exchange();

    assertThat(spans(kept)).isNotEmpty();
    tracing.forceFlush().join(5, TimeUnit.SECONDS);
    assertThat(exporter.getFinishedSpanItems()).noneMatch(span -> span.getTraceId().equals(trace));
  }

  @Test
  void answeredFailureIsSentAwayToo() {
    client.get().uri("/outages/a").header("traceparent", parent).exchange();

    assertThat(spans(trace)).isNotEmpty();
  }

  @Test
  void workThatFailsBehindAGoodAnswerIsSentAway() {
    assertThatThrownBy(
            () ->
                traces.handling(
                    "kafka",
                    "topic",
                    "group",
                    List.of(parent),
                    () -> {
                      throw new IllegalStateException("on purpose");
                    }))
        .hasMessage("on purpose");

    assertThat(spans(trace)).isNotEmpty();
  }

  @Test
  void handlerWorksInsideTheTraceWhenThereIsOnlyOne() {
    String other = parent.replace(trace, trace.substring(1) + "1");
    AtomicReference<String> seen = new AtomicReference<>();

    traces.handling(
        "kafka", "topic", "group", List.of(parent, parent), () -> seen.set(MDC.get("traceId")));
    assertThat(seen).hasValue(trace);

    traces.handling(
        "kafka", "topic", "group", List.of(parent, other), () -> seen.set(MDC.get("traceId")));
    assertThat(seen).hasValue(null);
  }

  @Test
  void inventedMethodIsNotWrittenDown(CapturedOutput output) {
    client
        .method(HttpMethod.valueOf("BREW"))
        .uri("/doors/a")
        .header("traceparent", parent)
        .exchange();

    assertThat(access(output).path("msg").asString()).startsWith("other ");
  }

  @Test
  void requestOfAStrangerLeavesNoLine(CapturedOutput output) {
    client.get().uri("/strangers/a").header("traceparent", parent).exchange();
    client.get().uri("/doors/a").header("traceparent", parent).exchange();

    assertThat(access(output).path("route").asString()).isEqualTo("/doors/{name}");
  }

  @Test
  void longTextKeepsItsBeginningAndItsEnd(CapturedOutput output) {
    client.get().uri("/stories/9000").header("traceparent", parent).exchange();

    assertThat(lines(output))
        .filteredOn(line -> line.path("event").asString().equals("story.told"))
        .singleElement()
        .satisfies(
            line ->
                assertThat(line.path("msg").asString())
                    .startsWith("begin password=***")
                    .endsWith("password=***  end")
                    .doesNotContain("=1")
                    .hasSizeBetween(16_000, 16_010));
  }

  @Test
  void oneOfAThousandRawEventsCarriesATrace() {
    assertThat(IntStream.range(0, 3_000).mapToObj(event -> traces.ofRawEvent("raw")))
        .filteredOn(Objects::nonNull)
        .hasSize(3);
  }

  @Test
  void problemNamesTheTrace() {
    for (String path : List.of("/refusals/a", "/failures/a", "/nowhere")) {
      ProblemDetail problem =
          client
              .get()
              .uri(path)
              .header("traceparent", parent)
              .exchange()
              .expectBody(ProblemDetail.class)
              .returnResult()
              .getResponseBody();
      assertThat(problem.getProperties()).as(path).containsEntry("traceId", trace);
    }
  }

  @ParameterizedTest
  @ValueSource(
      strings = {"", "nonsense", "00-00000000000000000000000000000000-00f067aa0ba902b7-01"})
  void traceThatIsNoneIsReplaced(String header) {
    assertThat(
            client
                .get()
                .uri("/doors/a")
                .header("traceparent", header)
                .exchange()
                .expectBody(String.class)
                .returnResult()
                .getResponseBody())
        .matches("(?!0{32})[0-9a-f]{32}");
  }

  @Test
  void healthCheckLeavesNoLine(CapturedOutput output) {
    client.get().uri("/actuator/health/liveness").header("traceparent", parent).exchange();
    client.get().uri("/doors/a").header("traceparent", parent).exchange();

    assertThat(access(output).path("route").asString()).isEqualTo("/doors/{name}");
  }

  private List<SpanData> spans(String wanted) {
    return await()
        .until(
            () -> {
              tracing.forceFlush().join(5, TimeUnit.SECONDS);
              return exporter.getFinishedSpanItems().stream()
                  .filter(span -> span.getTraceId().equals(wanted))
                  .toList();
            },
            found -> !found.isEmpty());
  }

  private JsonNode access(CapturedOutput output) {
    List<JsonNode> found =
        await()
            .until(
                () ->
                    lines(output).stream()
                        .filter(line -> line.path("event").asString().equals("http.request"))
                        .filter(line -> line.path("traceId").asString().equals(trace))
                        .toList(),
                lines -> !lines.isEmpty());
    assertThat(found).hasSize(1);
    return found.getFirst();
  }

  private static List<JsonNode> lines(CapturedOutput output) {
    return output
        .getOut()
        .lines()
        .filter(line -> !line.isBlank())
        .map(JsonMapper.shared()::readTree)
        .toList();
  }
}
