package dev.faultline.intake.application;

import java.time.Duration;
import java.util.concurrent.TimeUnit;

public final class Quiet {

  private static final long LOOK_MILLIS = 10;

  private final long enough;
  private final long longest;
  private volatile long heardAt = System.nanoTime();

  public Quiet() {
    this(Duration.ofMillis(200), Duration.ofSeconds(5));
  }

  Quiet(Duration enough, Duration longest) {
    this.enough = enough.toNanos();
    this.longest = longest.toNanos();
  }

  public void heard() {
    heardAt = System.nanoTime();
  }

  public void await() {
    long begun = System.nanoTime();
    heardAt = begun;
    try {
      while (System.nanoTime() - heardAt < enough && System.nanoTime() - begun < longest) {
        TimeUnit.MILLISECONDS.sleep(LOOK_MILLIS);
      }
    } catch (InterruptedException hurried) {
      Thread.currentThread().interrupt();
    }
  }
}
