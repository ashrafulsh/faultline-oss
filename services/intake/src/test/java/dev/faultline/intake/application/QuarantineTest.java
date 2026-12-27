package dev.faultline.intake.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.Mockito.mock;

import dev.faultline.intake.domain.QuarantinedEvent;
import dev.faultline.intake.domain.Rejection;
import dev.faultline.intake.domain.SourceChannel;
import dev.faultline.platformtest.MovingClock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;

class QuarantineTest {

  private final MovingClock clock = new MovingClock(Instant.parse("2027-01-01T00:00:00Z"));
  private final List<QuarantinedEvent> stored = new ArrayList<>();
  private final Quarantine quarantine =
      new Quarantine(stored::addAll, mock(QuarantineShelf.class), clock);

  @Test
  void oneAddressFillsTenRowsAMinute() {
    put("10.1.1.1", 50);
    put("10.1.1.2", 1);

    assertThat(stored()).isEqualTo(11);

    clock.advance(Duration.ofSeconds(59));
    put("10.1.1.1", 1);
    assertThat(stored()).isEqualTo(11);
    clock.advance(Duration.ofSeconds(1));
    put("10.1.1.1", 1);
    assertThat(stored()).isEqualTo(12);
  }

  @Test
  void allAddressesTogetherFillAThousandRowsAMinute() {
    for (int address = 0; address < 3_000; address++) {
      put("10.1.%d.%d".formatted(address / 250, address % 250), 1);
    }

    assertThat(stored()).isEqualTo(1_000);
  }

  @Test
  void databaseThatIsAwayStopsNothing() {
    Quarantine away =
        new Quarantine(
            events -> {
              throw new DataAccessResourceFailureException("away");
            },
            mock(QuarantineShelf.class),
            clock);
    away.put("10.1.1.1", SourceChannel.SNMP_TRAP, "x".repeat(500), Rejection.UNKNOWN_USER, null);

    assertThatCode(away::store).doesNotThrowAnyException();
  }

  @Test
  void identityIsCut() {
    quarantine.put(
        "10.1.1.1", SourceChannel.SNMP_TRAP, "x".repeat(500), Rejection.UNKNOWN_USER, null);
    quarantine.store();

    assertThat(stored.getFirst().identity()).hasSize(200);
  }

  private void put(String address, int times) {
    for (int time = 0; time < times; time++) {
      quarantine.put(
          address,
          SourceChannel.SNMP_TRAP,
          "80007ed905/nms",
          Rejection.UNKNOWN_ENGINE,
          new byte[1]);
    }
  }

  private int stored() {
    quarantine.store();
    return stored.size();
  }
}
