package dev.faultline.intake.application;

import dev.faultline.intake.domain.Rejection;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.EnumMap;
import java.util.Map;
import org.springframework.stereotype.Component;

@Component
public class IntakeCounts {

  private final MeterRegistry metrics;
  private final Map<Rejection, Counter> rejected = new EnumMap<>(Rejection.class);
  private final Counter discovery;
  private final Counter lost;
  private final Counter repeated;
  private final Counter droppedByTheSocket;

  IntakeCounts(MeterRegistry metrics) {
    this.metrics = metrics;
    for (Rejection reason : Rejection.values()) {
      rejected.put(reason, metrics.counter("faultline.intake.rejected", "reason", reason.word()));
    }
    discovery = metrics.counter("faultline.intake.discovery");
    repeated = metrics.counter("faultline.ves.repeat");
    lost = metrics.counter("faultline.intake.lost");
    droppedByTheSocket = metrics.counter("faultline.intake.socket.dropped");
  }

  public void received(String channel) {
    metrics.counter("faultline.intake.received", "channel", channel).increment();
  }

  public void refusedConnection(String reason) {
    metrics.counter("faultline.intake.tls.refused", "reason", reason).increment();
  }

  void rejected(Rejection reason) {
    rejected.get(reason).increment();
  }

  void discovery() {
    discovery.increment();
  }

  void repeated(int events) {
    repeated.increment(events);
  }

  public void answeredVes(int code) {
    metrics.counter("faultline.ves.response", "code", Integer.toString(code)).increment();
  }

  void droppedByTheSocket(long messages) {
    droppedByTheSocket.increment(messages);
  }

  public void lost(int events) {
    lost.increment(events);
  }
}
