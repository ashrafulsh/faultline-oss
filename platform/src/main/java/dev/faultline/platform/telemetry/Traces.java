package dev.faultline.platform.telemetry;

import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import io.micrometer.tracing.propagation.Propagator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;
import org.jspecify.annotations.Nullable;

public final class Traces {

  public static final String HEADER = "traceparent";
  public static final Traces NONE = new Traces(Tracer.NOOP, Propagator.NOOP);
  private static final int RAW_EVENTS_FOR_ONE = 1_000;

  private final Tracer tracer;
  private final Propagator propagator;
  private final AtomicLong rawEvents = new AtomicLong();

  Traces(Tracer tracer, Propagator propagator) {
    this.tracer = tracer;
    this.propagator = propagator;
  }

  public @Nullable String current() {
    Span span = tracer.currentSpan();
    return span == null ? null : header(span);
  }

  public @Nullable String ofRawEvent(String topic) {
    if (rawEvents.getAndIncrement() % RAW_EVENTS_FOR_ONE != 0) {
      return null;
    }
    Span span = tracer.spanBuilder().setNoParent().name("receive " + topic).start();
    span.end();
    return header(span);
  }

  public Sending sending(String system, String topic, String parent) {
    Span span = begin(Span.Kind.PRODUCER, "publish", system, topic, parent);
    String header = header(span);
    return new Sending(span, header == null ? parent : header);
  }

  public void handling(
      String system, String topic, String group, List<@Nullable String> parents, Runnable work) {
    List<String> traced = parents.stream().filter(Objects::nonNull).distinct().toList();
    List<Span> spans =
        traced.stream()
            .map(
                parent ->
                    begin(Span.Kind.CONSUMER, "process", system, topic, parent)
                        .tag("messaging.consumer.group.name", group))
            .toList();
    boolean oneTrace = traced.size() == 1 && parents.stream().allMatch(Objects::nonNull);
    try (Tracer.SpanInScope _ = tracer.withSpan(oneTrace ? spans.getFirst() : null)) {
      work.run();
    } catch (RuntimeException failure) {
      spans.forEach(span -> span.error(failure));
      throw failure;
    } finally {
      spans.forEach(Span::end);
    }
  }

  private Span begin(Span.Kind kind, String operation, String system, String topic, String parent) {
    return propagator
        .extract(parent, (header, name) -> HEADER.equals(name) ? header : null)
        .kind(kind)
        .name(operation + " " + topic)
        .tag("messaging.system", system)
        .tag("messaging.destination.name", topic)
        .start();
  }

  private @Nullable String header(Span span) {
    Map<String, String> headers = new HashMap<>();
    propagator.inject(span.context(), headers, Map::put);
    return headers.get(HEADER);
  }

  public static final class Sending {

    private final Span span;
    private final String header;
    private long messages;

    private Sending(Span span, String header) {
      this.span = span;
      this.header = header;
    }

    public String header() {
      messages++;
      return header;
    }

    public void end(boolean arrived) {
      span.tag("messaging.batch.message_count", messages);
      if (!arrived) {
        span.tag("outcome", "HELD_BACK");
      }
      span.end();
    }
  }
}
