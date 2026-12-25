package dev.faultline.platform.telemetry;

import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SpanExporter;
import java.util.Collection;
import java.util.List;

record SafeSpans(SpanExporter exporter, Share share) implements SpanExporter {

  private static final AttributeKey<String> ANSWER = AttributeKey.stringKey("status");

  @Override
  public CompletableResultCode export(Collection<SpanData> spans) {
    List<SpanData> safe =
        spans.stream()
            .filter(span -> failed(span) || share.has(span.getTraceId()))
            .<SpanData>map(SafeSpan::new)
            .toList();
    return safe.isEmpty() ? CompletableResultCode.ofSuccess() : exporter.export(safe);
  }

  private static boolean failed(SpanData span) {
    String answer = span.getAttributes().get(ANSWER);
    return span.getStatus().getStatusCode() == StatusCode.ERROR
        || answer != null && answer.startsWith("5");
  }

  @Override
  public CompletableResultCode flush() {
    return exporter.flush();
  }

  @Override
  public CompletableResultCode shutdown() {
    return exporter.shutdown();
  }
}
