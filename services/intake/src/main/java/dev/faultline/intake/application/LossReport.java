package dev.faultline.intake.application;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.OptionalLong;

public class LossReport {

  private static final Duration BETWEEN_WARNINGS = Duration.ofSeconds(10);

  private final Clock clock;
  private Instant nextWarning = Instant.MIN;
  private long unreported;

  public LossReport(Clock clock) {
    this.clock = clock;
  }

  public synchronized OptionalLong lost(int events) {
    unreported += events;
    return overdue();
  }

  public synchronized OptionalLong overdue() {
    Instant now = clock.instant();
    if (unreported == 0 || now.isBefore(nextWarning)) {
      return OptionalLong.empty();
    }
    nextWarning = now.plus(BETWEEN_WARNINGS);
    long reported = unreported;
    unreported = 0;
    return OptionalLong.of(reported);
  }
}
