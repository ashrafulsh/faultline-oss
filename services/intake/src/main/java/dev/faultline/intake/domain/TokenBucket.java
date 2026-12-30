package dev.faultline.intake.domain;

import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

public final class TokenBucket {

  private static final double NANOS = TimeUnit.SECONDS.toNanos(1);

  private final double perSecond;
  private final double most;
  private final LongSupplier nanos;
  private double tokens;
  private long filledAt;

  public TokenBucket(int perSecond, int most, LongSupplier nanos) {
    this.perSecond = perSecond;
    this.most = most;
    this.nanos = nanos;
    tokens = most;
    filledAt = nanos.getAsLong();
  }

  public boolean take() {
    return takeUpTo(1) == 1;
  }

  public synchronized int takeUpTo(int wanted) {
    long now = nanos.getAsLong();
    tokens = Math.min(most, tokens + (now - filledAt) / NANOS * perSecond);
    filledAt = now;
    int taken = (int) Math.min(wanted, tokens);
    tokens -= taken;
    return taken;
  }

  public synchronized void giveBack(int unused) {
    tokens = Math.min(most, tokens + unused);
  }
}
