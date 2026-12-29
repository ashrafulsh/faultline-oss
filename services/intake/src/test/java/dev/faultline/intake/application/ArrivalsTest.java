package dev.faultline.intake.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import dev.faultline.intake.application.Arrivals.Content;
import dev.faultline.intake.application.EventPublisher.Receipt;
import dev.faultline.intake.domain.AccountMinute;
import dev.faultline.intake.domain.Folding;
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
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class ArrivalsTest {

  private static final Instant NOW = Instant.parse("2027-01-01T00:00:00Z");

  private record Published(SourceEvent event, Receipt receipt) {}

  private static final class Kept implements AccountStore {
    private final List<AccountMinute> minutes = new ArrayList<>();

    @Override
    public void add(Entry entry) {
      minutes.addAll(entry.minutes());
    }

    @Override
    public void removeBefore(Instant oldest) {}
  }

  private final MovingClock clock = new MovingClock(NOW);
  private final SimpleMeterRegistry metrics = new SimpleMeterRegistry();
  private final Kept store = new Kept();
  private final Accounts accounts =
      new Accounts(store, new SeenEmpty(() -> Instant.MAX), metrics, clock);
  private final List<Published> published = new ArrayList<>();
  private final SourceWatch watch = mock(SourceWatch.class);
  private final Arrivals arrivals =
      new Arrivals(
          (event, receipt) -> published.add(new Published(event, receipt)),
          mock(SeenUsers.class),
          new SourceTraffic(new RejectionWatch(clock, metrics), accounts, clock),
          watch,
          new IntakeCounts(metrics),
          accounts,
          clock);
  private final Sender sender = sender();
  private final AtomicInteger stored = new AtomicInteger();
  private final AtomicInteger lost = new AtomicInteger();

  @Test
  void oneAnswerEndsTheReceiptsOfAllThatWereFolded() {
    send(sender, SourceChannel.SNMP_INFORM, Folding.UNFOLDED + 3, informed(10));
    assertThat(published).hasSize(Folding.UNFOLDED);

    later();

    assertThat(published).hasSize(Folding.UNFOLDED + 1);
    Published folded = published.getLast();
    assertThat(folded.event().repeatCount()).isEqualTo(3);
    assertThat(folded.receipt().heldBytes()).isEqualTo(30);
    folded.receipt().whenStored().run();
    assertThat(stored).hasValue(3);
    assertThat(lost).hasValue(0);
    folded.receipt().whenLost().run();
    assertThat(lost).hasValue(3);
  }

  @Test
  void eventsThatNobodyWaitsForStayWithoutAReceipt() {
    send(sender, SourceChannel.SNMP_TRAP, Folding.UNFOLDED + 3, Receipt.NONE);
    later();

    assertThat(published).allSatisfy(one -> assertThat(one.receipt()).isSameAs(Receipt.NONE));
  }

  @Test
  void aBusySourceDoesNotFoldAnother() {
    send(sender, SourceChannel.SNMP_TRAP, Folding.UNFOLDED + 5, Receipt.NONE);
    published.clear();

    send(sender(), SourceChannel.SNMP_TRAP, Folding.UNFOLDED, Receipt.NONE);

    assertThat(published).hasSize(Folding.UNFOLDED);
  }

  @Test
  void vesIsNeverHeldBack() {
    send(sender, SourceChannel.VES, Folding.UNFOLDED + 3, informed(1));

    assertThat(published).hasSize(Folding.UNFOLDED + 3);
  }

  @Test
  void theEndLeavesNothingBehind() {
    arrivals.start();
    send(sender, SourceChannel.SNMP_TRAP, Folding.UNFOLDED + 2, Receipt.NONE);

    arrivals.stop();

    assertThat(published).hasSize(Folding.UNFOLDED + 1);
    assertThat(published.getLast().event().repeatCount()).isEqualTo(2);
  }

  @Test
  void eachEventIsReceivedWhenItComes() {
    send(sender, SourceChannel.SNMP_TRAP, Folding.UNFOLDED + 5, Receipt.NONE);

    accounts.flush();

    assertThat(store.minutes)
        .singleElement()
        .extracting(AccountMinute::received)
        .isEqualTo(Folding.UNFOLDED + 5L);
  }

  private void later() {
    clock.advance(Duration.ofSeconds(1));
    arrivals.publishOverdue();
  }

  private Receipt informed(long bytes) {
    return new Receipt(bytes, stored::incrementAndGet, lost::incrementAndGet);
  }

  private void send(Sender from, SourceChannel channel, int count, Receipt receipt) {
    for (int i = 0; i < count; i++) {
      arrivals.accept(
          arrivals.now(),
          from,
          Trust.HIGH,
          channel,
          new Content(
              UUID.randomUUID(),
              null,
              new SourceSeq(null, (long) i, null, null),
              false,
              new Snmp("1.3", List.of()),
              null,
              null),
          receipt);
    }
  }

  private static Sender sender() {
    return new Sender(UUID.randomUUID(), UUID.randomUUID(), null, UUID.randomUUID());
  }
}
