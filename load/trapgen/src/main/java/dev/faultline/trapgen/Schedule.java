package dev.faultline.trapgen;

import java.time.Duration;
import java.util.concurrent.TimeUnit;

final class Schedule {

  static final double MOST_LATE = 0.01;

  private static final long LATE = Duration.ofMillis(50).toNanos();
  private static final long SECOND = TimeUnit.SECONDS.toNanos(1);

  private final int perSecond;
  private long late;
  private long sent;
  private long lastAt;

  Schedule(int perSecond) {
    this.perSecond = perSecond;
  }

  long dueAt(long number) {
    return number / perSecond * SECOND + number % perSecond * SECOND / perSecond;
  }

  void sent(long number, long at) {
    sent++;
    lastAt = at;
    if (at - dueAt(number) > LATE) {
      late++;
    }
  }

  long sent() {
    return sent;
  }

  double lateShare() {
    return sent == 0 ? 0 : (double) late / sent;
  }

  long achieved() {
    return lastAt == 0 ? 0 : Math.round((double) (sent - 1) * SECOND / lastAt);
  }

  boolean isKept() {
    return lateShare() <= MOST_LATE;
  }
}
