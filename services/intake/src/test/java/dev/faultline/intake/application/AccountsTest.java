package dev.faultline.intake.application;

import static org.assertj.core.api.Assertions.assertThat;

import dev.faultline.intake.domain.AccountMinute;
import dev.faultline.intake.domain.Sender;
import dev.faultline.intake.domain.Snmp;
import dev.faultline.intake.domain.SourceChannel;
import dev.faultline.intake.domain.SourceEvent;
import dev.faultline.intake.domain.SourceSeq;
import dev.faultline.intake.domain.Trust;
import dev.faultline.platformtest.MovingClock;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.springframework.dao.TransientDataAccessResourceException;

class AccountsTest {

  private static final Instant MINUTE = Instant.parse("2027-01-01T00:00:00Z");
  private static final UUID NOBODY = new UUID(0, 0);

  private static final class Kept implements AccountStore {
    private final List<List<AccountMinute>> calls = new ArrayList<>();
    private boolean isAway;

    @Override
    public void add(Collection<AccountMinute> minutes) {
      if (isAway) {
        throw new TransientDataAccessResourceException("away");
      }
      calls.add(List.copyOf(minutes));
    }

    @Override
    public void removeBefore(Instant oldest) {}
  }

  private final MovingClock clock = new MovingClock(MINUTE.plusSeconds(59));
  private final Kept store = new Kept();
  private final SimpleMeterRegistry metrics = new SimpleMeterRegistry();
  private final Accounts accounts = new Accounts(store, metrics, clock);
  private final Sender sender = sender();

  @Test
  void everyEventEndsInOneBucketOfTheMinuteItCame() {
    Instant at = clock.instant();
    IntStream.range(0, 7).forEach(i -> accounts.received(sender, at));
    accounts.rejected(sender);
    clock.advance(Duration.ofSeconds(30));
    accounts.published(event(sender, at, 4));
    accounts.published(event(sender, at, 1));
    accounts.dropped(event(sender, at, 2));

    accounts.flush();

    assertThat(store.calls)
        .containsExactly(
            List.of(new AccountMinute(sender.tenant(), sender.source(), MINUTE, 8, 2, 3, 0, 1, 2)));
  }

  @Test
  void whatNobodyRegisteredStandsOnTheZeroSource() {
    accounts.rejected(null);
    accounts.rejected(null);

    accounts.flush();

    assertThat(store.calls)
        .containsExactly(List.of(new AccountMinute(NOBODY, NOBODY, MINUTE, 2, 0, 0, 0, 2, 0)));
  }

  @Test
  void allSourcesGoOutInOneCallAndOnlyOnce() {
    IntStream.range(0, 50).forEach(i -> accounts.received(sender(), clock.instant()));

    accounts.flush();
    accounts.flush();

    assertThat(store.calls).hasSize(1);
    assertThat(store.calls.getFirst()).hasSize(50);
  }

  @Test
  void numbersThatCouldNotBeWrittenAreWrittenWithTheNext() {
    accounts.received(sender, clock.instant());
    store.isAway = true;
    accounts.flush();
    accounts.received(sender, clock.instant());
    accounts.published(event(sender, clock.instant(), 1));
    store.isAway = false;

    accounts.flush();

    assertThat(store.calls)
        .containsExactly(
            List.of(new AccountMinute(sender.tenant(), sender.source(), MINUTE, 2, 1, 0, 0, 0, 0)));
  }

  @Test
  void anEventWithoutAnEndShowsWhenItsMinuteIsSettled() {
    Instant at = clock.instant();
    accounts.received(sender, at);
    accounts.received(sender, at);
    accounts.flush();
    assertThat(imbalance()).isZero();

    accounts.published(event(sender, at, 1));
    clock.advance(Accounts.SETTLED.plusMinutes(1));
    assertThat(imbalance()).isEqualTo(1);

    accounts.dropped(event(sender, at, 1));
    assertThat(imbalance()).isZero();
  }

  @Test
  void tooManyAndTooFewDoNotHideEachOther() {
    accounts.received(sender, MINUTE);
    accounts.published(event(sender, MINUTE.plusSeconds(60), 1));
    clock.advance(Accounts.SETTLED.plusMinutes(2));

    assertThat(imbalance()).isEqualTo(2);
  }

  private double imbalance() {
    return metrics.get("faultline.intake.accounting.imbalance").gauge().value();
  }

  private static Sender sender() {
    return new Sender(UUID.randomUUID(), UUID.randomUUID(), null, UUID.randomUUID());
  }

  static SourceEvent event(Sender sender, Instant at, int count) {
    return new SourceEvent(
        UUID.randomUUID(),
        sender.tenant(),
        sender.source(),
        null,
        Trust.HIGH,
        SourceChannel.SNMP_TRAP,
        at,
        null,
        new SourceSeq(null, null, null, null),
        count,
        at,
        false,
        new Snmp("1.3", List.of()),
        null,
        null);
  }
}
