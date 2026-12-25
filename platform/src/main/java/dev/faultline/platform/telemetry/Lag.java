package dev.faultline.platform.telemetry;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tag;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.jspecify.annotations.Nullable;

public final class Lag {

  private final Clock clock;
  private Duration measured = Duration.ZERO;
  private @Nullable Instant blindSince;

  public Lag(Clock clock) {
    this.clock = clock;
  }

  public static Lag shown(MeterRegistry metrics, String name, List<Tag> tags, Clock clock) {
    return metrics.gauge(name, tags, new Lag(clock), lag -> lag.now().toMillis() / 1000.0);
  }

  public synchronized void is(Duration age) {
    measured = age;
    blindSince = null;
  }

  public synchronized void isUnknown() {
    if (blindSince == null) {
      blindSince = clock.instant();
    }
  }

  public synchronized Duration now() {
    Duration blind =
        blindSince == null ? Duration.ZERO : Duration.between(blindSince, clock.instant());
    return blind.isNegative() ? measured : measured.plus(blind);
  }
}
