package dev.faultline.intake.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import dev.faultline.intake.application.EventPublisher.Receipt;
import dev.faultline.intake.domain.Anchors;
import dev.faultline.intake.domain.Binding;
import dev.faultline.intake.domain.Registry;
import dev.faultline.intake.domain.Rejection;
import dev.faultline.intake.domain.Sender;
import dev.faultline.intake.domain.SourceEvent;
import dev.faultline.intake.domain.VesEvent;
import dev.faultline.intake.domain.VesLogin;
import dev.faultline.platformtest.MovingClock;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class VesIntakeTest {

  private static final Instant NOW = Instant.parse("2027-01-01T00:00:00Z");
  private static final Sender SENDER =
      new Sender(UUID.randomUUID(), UUID.randomUUID(), null, UUID.randomUUID());
  private static final String USER = "flinvented00";
  private static final String SECRET = "invented-secret";
  private static final String HERE = "10.211.7.10";

  private record Published(SourceEvent event, Receipt receipt) {}

  private final MovingClock clock = new MovingClock(NOW);
  private final SimpleMeterRegistry metrics = new SimpleMeterRegistry();
  private final List<Published> published = new ArrayList<>();
  private final LiveRegistry sources = mock(LiveRegistry.class);
  private final RejectionWatch watch = new RejectionWatch(clock, metrics);
  private final Accounts accounts = mock(Accounts.class);
  private final SourceTraffic traffic = new SourceTraffic(watch, accounts, clock);
  private VesIntake intake;

  @BeforeEach
  void register() {
    when(sources.current())
        .thenReturn(
            new Registry(
                List.of(),
                Map.of(),
                Map.of(),
                Map.of(),
                Map.of(USER, new VesLogin(SENDER, Binding.hash(SECRET))),
                Anchors.NONE,
                Map.of()));
    intake = started();
  }

  @Test
  void f09T12_failureIsAnsweredAndTheNextRepeatIsANewArrival() {
    CompletableFuture<Boolean> first = receive(event("1"));
    published.getFirst().receipt().whenLost().run();
    assertThat(first).isCompletedWithValue(false);

    CompletableFuture<Boolean> second = receive(event("1"));
    published.getLast().receipt().whenStored().run();

    assertThat(second).isCompletedWithValue(true);
    assertThat(published).hasSize(2);
    assertThat(receive(event("1"))).isCompletedWithValue(true);
    assertThat(published).hasSize(2);
    assertThat(repeats()).isEqualTo(1);
    assertThat(metrics.counter("faultline.intake.received", "channel", "VES").count()).isEqualTo(2);
  }

  @Test
  void f09T12_twoCopiesAtOnceArePublishedOnce() {
    CompletableFuture<Boolean> first = receive(event("1"));
    CompletableFuture<Boolean> second = receive(event("1"));

    assertThat(second).isCompletedWithValue(false);
    assertThat(first).isNotDone();
    published.getFirst().receipt().whenStored().run();

    assertThat(first).isCompletedWithValue(true);
    assertThat(published).hasSize(1);
    assertThat(repeats()).isZero();
  }

  @Test
  void f09T12_newProcessPublishesTheRepeat() {
    receive(event("1"));
    intake = started();

    receive(event("1"));

    assertThat(published).hasSize(2);
    assertThat(published.getFirst().event().messageId())
        .isEqualTo(published.getLast().event().messageId());
  }

  @Test
  void batchIsStoredWhenItsLastEventIs() {
    CompletableFuture<Boolean> batch = receive(event("1"), event("2"), event("1"));
    assertThat(published).hasSize(2);
    assertThat(repeats()).isEqualTo(1);

    published.getFirst().receipt().whenStored().run();
    assertThat(batch).isNotDone();
    assertThat(receive(event("1"))).isCompletedWithValue(false);
    published.getLast().receipt().whenStored().run();

    assertThat(batch).isCompletedWithValue(true);
    assertThat(receive(event("1"), event("2"))).isCompletedWithValue(true);
    assertThat(published).hasSize(2);
  }

  @Test
  void batchIsForgottenWhenOneOfItIsLost() {
    CompletableFuture<Boolean> batch = receive(event("1"), event("2"));
    published.getFirst().receipt().whenLost().run();
    published.getLast().receipt().whenStored().run();

    assertThat(batch).isCompletedWithValue(false);
    receive(event("1"), event("2"));
    assertThat(published).hasSize(4);
  }

  @Test
  void memoryIsAccountedOnceForTheWholeBatch() {
    intake.receive(SENDER, List.of(event("1"), event("2")), 1_000);

    assertThat(published).extracting(one -> one.receipt().heldBytes()).containsExactly(500L, 500L);
  }

  @Test
  void errorLeavesNoMarkBehind() {
    EventPublisher broken = mock(EventPublisher.class);
    doThrow(new IllegalStateException("broken")).when(broken).publish(any(), any());
    VesIntake failing = started(broken);

    assertThatIllegalStateException()
        .isThrownBy(() -> failing.receive(SENDER, List.of(event("1")), 1));
    assertThatIllegalStateException()
        .isThrownBy(() -> failing.receive(SENDER, List.of(event("1")), 1));
  }

  @Test
  void onlyTheRightSecretOfAKnownUserOpens() {
    assertThat(intake.login(USER, SECRET, HERE)).contains(SENDER);
    assertThat(intake.login(USER, "wrong", HERE)).isEmpty();
    assertThat(intake.login("nobody", "", HERE)).isEmpty();
    assertThat(intake.login("nobody", SECRET, HERE)).isEmpty();
    assertThat(rejected(Rejection.WRONG_SECRET)).isEqualTo(1);
    assertThat(rejected(Rejection.UNKNOWN_USER)).isEqualTo(2);
  }

  private VesIntake started() {
    return started((event, receipt) -> published.add(new Published(event, receipt)));
  }

  private VesIntake started(EventPublisher publisher) {
    IntakeCounts counts = new IntakeCounts(metrics);
    return new VesIntake(
        sources,
        new Arrivals(
            publisher,
            mock(SeenUsers.class),
            traffic,
            mock(SourceWatch.class),
            counts,
            accounts,
            clock),
        traffic,
        new WrongSecrets(clock),
        new VesRepeats(clock),
        counts);
  }

  private CompletableFuture<Boolean> receive(VesEvent... events) {
    return intake.receive(SENDER, List.of(events), 1);
  }

  private double repeats() {
    return metrics.counter("faultline.ves.repeat").count();
  }

  private double rejected(Rejection reason) {
    return metrics.counter("faultline.intake.rejected", "reason", reason.word()).count();
  }

  private static VesEvent event(String id) {
    return new VesEvent(id, 1, NOW, Map.of("commonEventHeader", Map.of("eventId", id)));
  }
}
