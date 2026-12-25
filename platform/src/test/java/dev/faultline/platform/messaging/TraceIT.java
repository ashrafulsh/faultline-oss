package dev.faultline.platform.messaging;

import static java.util.stream.Collectors.toSet;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.data.SpanData;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.ContextConfiguration;

@SpringBootTest(properties = "faultline.traces.share=1")
@ContextConfiguration(initializers = MessagingServices.class)
class TraceIT extends MessagingTest {

  @TestConfiguration
  static class Capture {

    @Bean
    InMemorySpanExporter captured() {
      return InMemorySpanExporter.create();
    }
  }

  private static final AttributeKey<String> MESSAGES =
      AttributeKey.stringKey("messaging.batch.message_count");

  @Autowired private Tracer tracer;
  @Autowired private InMemorySpanExporter exporter;
  @Autowired private SdkTracerProvider tracing;

  @Test
  void f04T05_oneTraceGoesFromTheChangeThroughBothBrokersToTheHandlers() {
    String key = freshKey();
    Span request = tracer.nextSpan().name("request").start();
    try (Tracer.SpanInScope _ = tracer.withSpan(request)) {
      publish(VELDMARK, Stream.of(event(key, 1, 0), job(key)).toList());
    } finally {
      request.end();
    }

    Set<String> expected =
        Set.of(
            "request",
            "publish " + Effects.TOPIC,
            "process " + Effects.TOPIC,
            "publish " + Outbox.QUEUE + JobEffects.QUEUE,
            "process " + JobEffects.QUEUE,
            "query");
    await().atMost(PATIENCE).until(() -> names(request).containsAll(expected));
    assertThat(spans(request))
        .filteredOn(span -> span.getName().equals("query"))
        .allSatisfy(span -> assertThat(span.toString()).doesNotContain(key));
  }

  @Test
  void batchOfOneTraceIsOneSpanAndNotOnePerMessage() {
    relays.stop();
    String key = freshKey();
    Span request = tracer.nextSpan().name("request").start();
    try (Tracer.SpanInScope _ = tracer.withSpan(request)) {
      publish(VELDMARK, numbered(key, 50));
    } finally {
      request.end();
    }
    relays.start();
    awaitEffects(key, 50);

    await().atMost(PATIENCE).until(() -> names(request).contains("process " + Effects.TOPIC));
    assertThat(spans(request))
        .filteredOn(span -> span.getName().equals("publish " + Effects.TOPIC))
        .singleElement()
        .satisfies(span -> assertThat(span.getAttributes().get(MESSAGES)).isEqualTo("50"));
    assertThat(spans(request))
        .filteredOn(span -> span.getName().startsWith("process "))
        .hasSizeLessThan(10);
  }

  @Test
  void messagesWithoutATraceLeaveNone() {
    String key = freshKey();
    publish(VELDMARK, IntStream.range(0, 3).mapToObj(number -> event(key, number, 0)).toList());
    awaitEffects(key, 3);
    tracing.forceFlush().join(5, TimeUnit.SECONDS);

    assertThat(exporter.getFinishedSpanItems())
        .filteredOn(span -> !span.getParentSpanContext().isValid())
        .extracting(SpanData::getName)
        .allMatch(name -> name.equals("request"));
  }

  private static Event job(String key) {
    return new Event(
        Outbox.QUEUE + JobEffects.QUEUE,
        key,
        "probe",
        1,
        Instant.EPOCH,
        new JobEffects.Data(VELDMARK, 1, 0));
  }

  private Set<String> names(Span wanted) {
    return spans(wanted).stream().map(SpanData::getName).collect(toSet());
  }

  private List<SpanData> spans(Span wanted) {
    tracing.forceFlush().join(5, TimeUnit.SECONDS);
    return exporter.getFinishedSpanItems().stream()
        .filter(span -> span.getTraceId().equals(wanted.context().traceId()))
        .toList();
  }
}
