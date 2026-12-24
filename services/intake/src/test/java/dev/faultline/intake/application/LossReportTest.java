package dev.faultline.intake.application;

import static org.assertj.core.api.Assertions.assertThat;

import dev.faultline.platformtest.MovingClock;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class LossReportTest {

  private final MovingClock clock = new MovingClock(Instant.parse("2027-01-01T00:00:00Z"));
  private final LossReport report = new LossReport(clock);

  @Test
  void warnsAtOnceThenEveryTenSecondsWithTheCountSinceTheLastWarning() {
    assertThat(report.lost()).hasValue(1);
    assertThat(report.lost()).isEmpty();
    clock.advance(Duration.ofMillis(9_999));
    assertThat(report.lost()).isEmpty();
    clock.advance(Duration.ofMillis(1));
    assertThat(report.lost()).hasValue(3);
    assertThat(report.lost()).isEmpty();
  }

  @Test
  void lastLossesAreReportedWhenNothingElseIsLost() {
    report.lost();
    report.lost();
    report.lost();
    assertThat(report.overdue()).isEmpty();
    clock.advance(Duration.ofSeconds(10));

    assertThat(report.overdue()).hasValue(2);
    clock.advance(Duration.ofSeconds(10));
    assertThat(report.overdue()).isEmpty();
  }
}
