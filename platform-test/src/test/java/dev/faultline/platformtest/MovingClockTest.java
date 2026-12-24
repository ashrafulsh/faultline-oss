package dev.faultline.platformtest;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

class MovingClockTest {

  private static final Instant START = Instant.parse("2027-01-01T00:00:00Z");

  @Test
  void movesOnlyWhenTold() {
    MovingClock clock = new MovingClock(START);
    Clock inDhaka = clock.withZone(ZoneId.of("Asia/Dhaka"));

    clock.advance(Duration.ofSeconds(10));

    assertThat(clock.instant()).isEqualTo(START.plusSeconds(10));
    assertThat(clock.getZone()).isEqualTo(ZoneOffset.UTC);
    assertThat(inDhaka.instant()).isEqualTo(START.plusSeconds(10));
    assertThat(inDhaka.getZone()).isEqualTo(ZoneId.of("Asia/Dhaka"));
  }
}
