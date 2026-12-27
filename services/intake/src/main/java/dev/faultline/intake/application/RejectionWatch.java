package dev.faultline.intake.application;

import dev.faultline.intake.domain.EngineLogin;
import dev.faultline.intake.domain.Rejection;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tags;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

@Component
public class RejectionWatch {

  private static final Logger LOG = LoggerFactory.getLogger(RejectionWatch.class);
  private static final Map<Rejection, Limit> LIMITS =
      Map.of(
          Rejection.BAD_DIGEST, new Limit(11, Duration.ofMinutes(1)),
          Rejection.NOT_IN_WINDOW, new Limit(20, Duration.ofMinutes(5)));

  private record Limit(int count, Duration within) {}

  private record Watched(UUID source, Rejection reason) {}

  private final Clock clock;
  private final Map<Watched, Deque<Instant>> latest = new HashMap<>();

  RejectionWatch(Clock clock, MeterRegistry metrics) {
    this.clock = clock;
    LIMITS
        .keySet()
        .forEach(
            reason ->
                metrics.gauge(
                    "faultline.intake.suspect.sources",
                    Tags.of("reason", reason.word()),
                    this,
                    watch -> watch.suspects(reason)));
  }

  public synchronized void rejected(EngineLogin login, Rejection reason) {
    Limit limit = LIMITS.get(reason);
    if (limit == null) {
      return;
    }
    Watched watched = new Watched(login.sender().source(), reason);
    boolean wasSuspect = isSuspect(watched);
    Deque<Instant> times = latest.computeIfAbsent(watched, first -> new ArrayDeque<>());
    if (times.size() == limit.count()) {
      times.removeFirst();
    }
    times.addLast(clock.instant());
    if (!wasSuspect && isSuspect(watched)) {
      LOG.warn(
          "source {} of operator {}: {} messages were rejected as {} within {} seconds",
          login.sender().source(),
          login.sender().tenant(),
          limit.count(),
          reason.word(),
          limit.within().toSeconds());
    }
  }

  public synchronized void forget(UUID source) {
    latest.keySet().removeIf(watched -> watched.source().equals(source));
  }

  synchronized long suspects(Rejection reason) {
    latest.keySet().removeIf(watched -> !isRecent(watched));
    return latest.keySet().stream()
        .filter(watched -> watched.reason() == reason && isSuspect(watched))
        .count();
  }

  synchronized boolean isSuspect(UUID source, Rejection reason) {
    return isSuspect(new Watched(source, reason));
  }

  private boolean isSuspect(Watched watched) {
    Limit limit = LIMITS.get(watched.reason());
    Deque<Instant> times = latest.get(watched);
    return times != null
        && times.size() == limit.count()
        && times.getFirst().plus(limit.within()).isAfter(clock.instant());
  }

  private boolean isRecent(Watched watched) {
    return latest
        .get(watched)
        .getLast()
        .plus(LIMITS.get(watched.reason()).within())
        .isAfter(clock.instant());
  }
}
