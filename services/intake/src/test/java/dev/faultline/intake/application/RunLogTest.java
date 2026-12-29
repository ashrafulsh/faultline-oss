package dev.faultline.intake.application;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.faultline.platformtest.MovingClock;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class RunLogTest {

  private static final Instant START = Instant.parse("2027-01-01T00:00:00Z");
  private static final UUID RUN = UUID.randomUUID();

  private final MovingClock clock = new MovingClock(START);
  private final RunStore store = mock();
  private final Accounts accounts = mock();
  private final RunLog log = new RunLog(store, accounts, clock, "intake-1");

  @BeforeEach
  void name() {
    when(accounts.run()).thenReturn(RUN);
  }

  @Test
  void aRunBeginsOnceWithTheMomentTheSocketsAreOpen() {
    clock.advance(Duration.ofSeconds(4));

    log.begin();
    log.begin();

    verify(store, times(1)).begin(RUN, "intake-1", START, START.plusSeconds(4));
  }

  @Test
  void aRunIsClosedAfterItsLastCountsAreStored() {
    when(accounts.flush()).thenReturn(true);
    log.begin();

    log.close();

    var order = inOrder(accounts, store);
    order.verify(accounts).flush();
    order.verify(store).close(RUN, START);
  }

  @Test
  void aRunWhoseCountsAreNotStoredOrThatNeverBeganStaysOpen() {
    when(accounts.flush()).thenReturn(true);
    log.close();

    when(accounts.flush()).thenReturn(false);
    log.begin();
    log.close();

    verify(store, never()).close(any(), any());
  }
}
