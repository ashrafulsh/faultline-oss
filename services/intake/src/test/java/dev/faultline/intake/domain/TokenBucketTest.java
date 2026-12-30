package dev.faultline.intake.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class TokenBucketTest {

  private long now;
  private final TokenBucket bucket = new TokenBucket(500, 5_000, () -> now);

  @Test
  void aBurstIsTakenAtOnceAndThenOnlyTheRate() {
    assertThat(taken(6_000)).isEqualTo(5_000);
    now += TimeUnit.SECONDS.toNanos(1);
    assertThat(taken(6_000)).isEqualTo(500);
    now += TimeUnit.MILLISECONDS.toNanos(1);
    assertThat(bucket.take()).isFalse();
    now += TimeUnit.MILLISECONDS.toNanos(1);
    assertThat(bucket.take()).isTrue();
  }

  @Test
  void neverHoldsMoreThanTheBurst() {
    now += TimeUnit.HOURS.toNanos(1);
    bucket.giveBack(100);

    assertThat(bucket.takeUpTo(6_000)).isEqualTo(5_000);
  }

  @Test
  void whatIsGivenBackCanBeTakenAgain() {
    assertThat(bucket.takeUpTo(5_000)).isEqualTo(5_000);
    bucket.giveBack(30);

    assertThat(bucket.takeUpTo(500)).isEqualTo(30);
  }

  private long taken(int tries) {
    return IntStream.range(0, tries).filter(i -> bucket.take()).count();
  }
}
