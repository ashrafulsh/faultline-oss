package dev.faultline.platform.telemetry;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

class LagTest {

  private static final Instant NOON = Instant.parse("2027-01-16T12:00:00Z");

  @Test
  void lagThatCannotBeMeasuredGrows() {
    Clock clock = mock();
    when(clock.instant()).thenReturn(NOON);
    SimpleMeterRegistry metrics = new SimpleMeterRegistry();
    Lag lag = Lag.shown(metrics, "lag", List.of(), clock);
    lag.is(Duration.ofSeconds(3));
    assertThat(metrics.get("lag").gauge().value()).isEqualTo(3);

    lag.isUnknown();
    when(clock.instant()).thenReturn(NOON.plusSeconds(40));
    lag.isUnknown();
    when(clock.instant()).thenReturn(NOON.plusSeconds(90));
    assertThat(metrics.get("lag").gauge().value()).isEqualTo(93);

    when(clock.instant()).thenReturn(NOON.minusSeconds(90));
    assertThat(lag.now()).isEqualTo(Duration.ofSeconds(3));

    lag.is(Duration.ZERO);
    assertThat(lag.now()).isZero();
  }
}
