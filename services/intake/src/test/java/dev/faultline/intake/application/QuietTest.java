package dev.faultline.intake.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.LockSupport;
import org.junit.jupiter.api.Test;

class QuietTest {

  private final Quiet quiet = new Quiet(Duration.ofMillis(100), Duration.ofMillis(600));

  @Test
  void endsWhenNothingWasHeardForAWhile() {
    assertThat(took()).isBetween(Duration.ofMillis(100), Duration.ofMillis(500));
  }

  @Test
  void whoeverGoesOnTalkingIsHeardUntilTheLongestTime() throws InterruptedException {
    AtomicBoolean isOver = new AtomicBoolean();
    Thread talker =
        Thread.ofPlatform()
            .start(
                () -> {
                  while (!isOver.get()) {
                    quiet.heard();
                    LockSupport.parkNanos(1_000_000);
                  }
                });

    Duration took = took();
    isOver.set(true);
    talker.join();

    assertThat(took).isGreaterThanOrEqualTo(Duration.ofMillis(600));
  }

  private Duration took() {
    long begun = System.nanoTime();
    quiet.await();
    return Duration.ofNanos(System.nanoTime() - begun);
  }
}
