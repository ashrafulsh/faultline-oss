package dev.faultline.intake.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import dev.faultline.intake.domain.AccountMinute;
import dev.faultline.intake.domain.Damaged;
import dev.faultline.intake.domain.Loss;
import dev.faultline.intake.domain.Sender;
import dev.faultline.intake.domain.Snmp;
import dev.faultline.intake.domain.SocketLoss;
import dev.faultline.intake.domain.SourceChannel;
import dev.faultline.intake.domain.SourceEvent;
import dev.faultline.intake.domain.SourceSeq;
import dev.faultline.intake.domain.Trust;
import dev.faultline.platformtest.MovingClock;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.springframework.dao.TransientDataAccessResourceException;

class AccountsTest {

  private static final Instant MINUTE = Instant.parse("2027-01-01T00:00:00Z");
  private static final UUID NOBODY = new UUID(0, 0);

  private static final class Kept implements AccountStore {
    private final List<List<AccountMinute>> calls = new ArrayList<>();
    private final List<Entry> entries = new ArrayList<>();
    private boolean isAway;

    @Override
    public void add(Entry entry) {
      if (isAway) {
        throw new TransientDataAccessResourceException("away");
      }
      entries.add(entry);
      if (!entry.minutes().isEmpty()) {
        calls.add(List.copyOf(entry.minutes()));
      }
    }

    @Override
    public void removeBefore(Instant oldest) {}
  }

  private final MovingClock clock = new MovingClock(MINUTE.plusSeconds(59));
  private final Kept store = new Kept();
  private Instant emptyAt = Instant.MAX;
  private final SimpleMeterRegistry metrics = new SimpleMeterRegistry();
  private final Accounts accounts =
      new Accounts(store, new SeenEmpty(() -> emptyAt), metrics, clock);
  private final Sender sender = sender();

  @Test
  void everyEventEndsInOneBucketOfTheMinuteItCame() {
    Instant at = clock.instant();
    IntStream.range(0, 7).forEach(i -> accounts.received(sender, at));
    accounts.rejected(sender);
    clock.advance(Duration.ofSeconds(30));
    accounts.published(event(sender, at, 4));
    accounts.published(event(sender, at, 1));
    accounts.dropped(event(sender, at, 2), Loss.Reason.QUEUE_FULL);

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

    accounts.dropped(event(sender, at, 1), Loss.Reason.QUEUE_FULL);
    assertThat(imbalance()).isZero();
  }

  @Test
  void tooManyAndTooFewDoNotHideEachOther() {
    accounts.received(sender, MINUTE);
    accounts.published(event(sender, MINUTE.plusSeconds(60), 1));
    clock.advance(Accounts.SETTLED.plusMinutes(2));

    assertThat(imbalance()).isEqualTo(2);
  }

  @Test
  void aSpooledEventMovesToPublishedInTheMinuteItCame() {
    Instant at = clock.instant();
    IntStream.range(0, 3).forEach(i -> accounts.received(sender, at));
    SourceEvent threefold = event(sender, at, 3);
    accounts.spooled(threefold);
    accounts.flush();
    clock.advance(Duration.ofMinutes(10));
    accounts.replayed(replayed(threefold, 4, 80));
    assertThat(accounts.storedPosition("common")).isNull();

    accounts.flush();

    assertThat(store.calls)
        .containsExactly(
            List.of(new AccountMinute(sender.tenant(), sender.source(), MINUTE, 3, 0, 2, 1, 0, 0)),
            List.of(
                new AccountMinute(sender.tenant(), sender.source(), MINUTE, 0, 1, 0, -1, 0, 0)));
    assertThat(store.entries.getLast().positions())
        .isEqualTo(Map.of("common", new SpoolPosition(4, 80)));
    assertThat(accounts.storedPosition("common")).isEqualTo(new SpoolPosition(4, 80));
    assertThat(imbalance()).isZero();
  }

  @Test
  void aPositionThatCouldNotBeWrittenIsWrittenWithTheNextAndANewerOneWins() {
    store.isAway = true;
    accounts.replayed(replayed(event(sender, MINUTE, 1), 0, 10));
    accounts.flush();
    assertThat(accounts.storedPosition("common")).isNull();
    store.isAway = false;
    accounts.replayed(replayed(event(sender, MINUTE, 1), 0, 20));

    accounts.flush();
    accounts.flush();

    assertThat(store.entries.getFirst().positions())
        .isEqualTo(Map.of("common", new SpoolPosition(0, 20)));
    assertThat(store.entries.getLast().positions()).isEmpty();
    assertThat(accounts.storedPosition("common")).isEqualTo(new SpoolPosition(0, 20));
  }

  @Test
  void aPositionThatCouldNotBeWrittenIsNotForgottenWhenNothingFollows() {
    accounts.replayed(replayed(event(sender, MINUTE, 1), 0, 10));
    store.isAway = true;
    accounts.flush();
    store.isAway = false;

    accounts.flush();

    assertThat(store.entries.getLast().positions())
        .isEqualTo(Map.of("common", new SpoolPosition(0, 10)));
    assertThat(accounts.storedPosition("common")).isEqualTo(new SpoolPosition(0, 10));
  }

  @Test
  void whatTheSpoolCouldNotGiveBackIsLostWithItsReason() {
    SourceEvent refused = event(sender, MINUTE, 3);
    IntStream.range(0, 4).forEach(i -> accounts.received(sender, MINUTE));
    accounts.spooled(refused);
    accounts.spooled(event(sender, MINUTE, 1));

    accounts.replayed(
        new Replayed(
            "common",
            List.of(),
            List.of(refused),
            List.of(
                new Damaged(sender.tenant(), sender.source(), MINUTE),
                new Damaged(NOBODY, NOBODY, null)),
            new SpoolPosition(0, 90)));
    accounts.flush();

    AccountStore.Entry entry = store.entries.getFirst();
    assertThat(entry.minutes())
        .containsExactlyInAnyOrder(
            new AccountMinute(sender.tenant(), sender.source(), MINUTE, 4, 0, 0, 0, 0, 4),
            new AccountMinute(NOBODY, NOBODY, MINUTE, 0, 0, 0, -1, 0, 1));
    assertThat(entry.losses())
        .extracting(Loss::source, Loss::reason, Loss::count)
        .containsExactlyInAnyOrder(
            tuple(sender.source(), Loss.Reason.REFUSED_BY_KAFKA, 3L),
            tuple(sender.source(), Loss.Reason.SPOOL_CORRUPT, 1L),
            tuple(NOBODY, Loss.Reason.SPOOL_CORRUPT, 1L));
  }

  private static Replayed replayed(SourceEvent event, long file, long offset) {
    return new Replayed(
        "common", List.of(event), List.of(), List.of(), new SpoolPosition(file, offset));
  }

  @Test
  void lossesAreAddedUpPerSourceMinuteAndReason() {
    Instant at = MINUTE.plusSeconds(3);
    accounts.dropped(event(sender, at, 2), Loss.Reason.SPOOL_FULL);
    accounts.dropped(event(sender, at.plusSeconds(9), 1), Loss.Reason.SPOOL_FULL);
    accounts.dropped(event(sender, at, 1), Loss.Reason.QUEUE_FULL);
    store.isAway = true;
    accounts.flush();
    store.isAway = false;

    accounts.flush();
    accounts.flush();

    assertThat(store.entries.getFirst().losses())
        .containsExactlyInAnyOrder(
            loss(Loss.Reason.SPOOL_FULL, at, at.plusSeconds(9), 3),
            loss(Loss.Reason.QUEUE_FULL, at, at, 1));
    assertThat(store.entries.getLast().losses()).isEmpty();
  }

  @Test
  void f10T09_whatTheSystemDroppedIsReceivedAndDroppedWithTheNumberForThePlatformOnly() {
    Instant from = MINUTE.plusSeconds(3);
    store.isAway = true;
    accounts.droppedByTheSocket(1_200, from, from.plusSeconds(1));
    accounts.flush();
    store.isAway = false;
    accounts.droppedByTheSocket(4, from.plusSeconds(1), from.plusSeconds(2));
    accounts.flush();

    UUID socket = new UUID(0, 1);
    AccountStore.Entry entry = store.entries.getFirst();
    assertThat(entry.minutes())
        .containsExactly(new AccountMinute(NOBODY, socket, MINUTE, 1_204, 0, 0, 0, 0, 1_204));
    assertThat(entry.losses())
        .containsExactly(
            new Loss(
                NOBODY,
                socket,
                null,
                MINUTE,
                Loss.Reason.SOCKET_DROP,
                from,
                from.plusSeconds(2),
                1_204));
    assertThat(entry.socketLosses())
        .containsExactly(new SocketLoss(MINUTE, from, from.plusSeconds(2)));
    assertThat(imbalance()).isZero();
  }

  @Test
  void everythingBeforeTheOldestEventOnItsWayIsSafe() {
    Instant first = clock.instant();
    accounts.received(sender, first);
    clock.advance(Duration.ofSeconds(4));
    accounts.received(sender, clock.instant());
    accounts.received(sender, clock.instant());
    assertThat(safeUntil()).isEqualTo(first.minusSeconds(1));

    accounts.published(event(sender, first, 1));
    assertThat(safeUntil()).isEqualTo(first.plusSeconds(3));

    accounts.spooled(event(sender, clock.instant(), 2));
    clock.advance(Duration.ofSeconds(20));
    assertThat(safeUntil()).isEqualTo(clock.instant().minusSeconds(1));
    accounts.replayed(replayed(event(sender, first, 1), 0, 10));
    accounts.rejected(sender);
    assertThat(safeUntil()).isEqualTo(clock.instant().minusSeconds(1));
  }

  @Test
  void nothingIsSafeThatMayStillWaitInTheSocket() {
    emptyAt = clock.instant().minusSeconds(30);

    assertThat(safeUntil()).isEqualTo(emptyAt.minusSeconds(1));
  }

  private Instant safeUntil() {
    accounts.flush();
    return store.entries.getLast().safeUntil();
  }

  private Loss loss(Loss.Reason reason, Instant from, Instant to, long count) {
    return new Loss(sender.tenant(), sender.source(), null, MINUTE, reason, from, to, count);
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
        null,
        null);
  }
}
