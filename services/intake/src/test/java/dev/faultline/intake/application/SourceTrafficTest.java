package dev.faultline.intake.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;

import dev.faultline.intake.application.SourceTraffic.Rejected;
import dev.faultline.intake.domain.AuthProtocol;
import dev.faultline.intake.domain.Binding;
import dev.faultline.intake.domain.Binding.Generation;
import dev.faultline.intake.domain.Binding.Scheme;
import dev.faultline.intake.domain.EngineId;
import dev.faultline.intake.domain.EngineLogin;
import dev.faultline.intake.domain.EventSource;
import dev.faultline.intake.domain.KeyExtension;
import dev.faultline.intake.domain.LocalKeys;
import dev.faultline.intake.domain.Login;
import dev.faultline.intake.domain.PrivacyProtocol;
import dev.faultline.intake.domain.Rejection;
import dev.faultline.intake.domain.Sender;
import dev.faultline.intake.domain.SourceChannel;
import dev.faultline.intake.domain.SourcePlan;
import dev.faultline.intake.domain.Trust;
import dev.faultline.platformtest.MovingClock;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class SourceTrafficTest {

  private static final Instant NOON = Instant.parse("2027-01-01T12:00:00Z");

  private final MovingClock clock = new MovingClock(NOON);
  private final RejectionWatch watch = new RejectionWatch(clock, new SimpleMeterRegistry());
  private final Accounts accounts = mock(Accounts.class);
  private final SourceTraffic traffic = new SourceTraffic(watch, accounts, clock);
  private final UUID id = UUID.randomUUID();

  @Test
  void silentSourceWasSeenWhenItsLatestUserWas() {
    assertThat(traffic.of(source()).event()).isNull();
    assertThat(traffic.of(source(NOON.minusSeconds(90), null, NOON.minusSeconds(30))).event())
        .isEqualTo(NOON.minusSeconds(30));

    traffic.heard(id);

    assertThat(traffic.of(source(NOON.minusSeconds(30))).event()).isEqualTo(NOON);
    assertThat(traffic.of(source(NOON.plusSeconds(1))).event()).isEqualTo(NOON.plusSeconds(1));
  }

  @Test
  void refusedMessagesAreCountedAlsoWhenNobodyKnowsWhoseTheyAre() {
    Sender sender = device().sender();

    traffic.rejected(sender, Rejection.BAD_DIGEST);
    traffic.rejected(null, Rejection.UNREGISTERED);

    verify(accounts).rejected(sender);
    verify(accounts).rejected(null);
    verifyNoMoreInteractions(accounts);
  }

  @Test
  void rateFadesOverTheMinuteThatFollows() {
    hear(60);
    assertThat(rate()).isEqualTo(60);
    clock.advance(Duration.ofSeconds(60));
    assertThat(rate()).isEqualTo(60);
    clock.advance(Duration.ofSeconds(15));
    assertThat(rate()).isEqualTo(45);
    hear(5);
    assertThat(rate()).isEqualTo(50);

    clock.advance(Duration.ofSeconds(105));
    assertThat(rate()).isZero();
    hear(1);
    assertThat(rate()).isEqualTo(1);
    traffic.heard(UUID.randomUUID());
    assertThat(rate()).isEqualTo(1);
  }

  @Test
  void rejectionStandsBesideTheEventsAndTwentyOldMessagesMakeTheClockSuspect() {
    hear(3);
    for (int time = 0; time < 19; time++) {
      traffic.rejected(device().sender(), Rejection.NOT_IN_WINDOW);
    }
    assertThat(traffic.of(source()).isClockSuspect()).isFalse();
    clock.advance(Duration.ofSeconds(1));
    traffic.rejected(device().sender(), Rejection.NOT_IN_WINDOW);
    assertThat(traffic.of(source()).isClockSuspect()).isTrue();
    assertThat(traffic.of(source()).rejected())
        .isEqualTo(new Rejected(NOON.plusSeconds(1), Rejection.NOT_IN_WINDOW));
    assertThat(rate()).isEqualTo(3);

    hear(1);

    assertThat(traffic.of(source()).rejected()).isNotNull();

    traffic.forgetRejections(id);

    assertThat(traffic.of(source()).rejected()).isNull();
    assertThat(traffic.of(source()).isClockSuspect()).isFalse();
    assertThat(traffic.of(source()).event()).isEqualTo(NOON.plusSeconds(1));
    assertThat(rate()).isEqualTo(4);
  }

  private int rate() {
    return traffic.of(source()).eventsPerMinute();
  }

  private void hear(int times) {
    for (int time = 0; time < times; time++) {
      traffic.heard(id);
    }
  }

  private EventSource source(Instant... seen) {
    return new EventSource(
        id,
        new SourcePlan(
            "NR-AGG-03",
            SourceChannel.SNMP_TRAP,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            true,
            null),
        Trust.HIGH,
        Arrays.stream(seen)
            .map(at -> new Binding(Generation.CURRENT, Scheme.ENGINE_USER, "a/b", null, at))
            .toList(),
        1,
        NOON,
        NOON);
  }

  private EngineLogin device() {
    return new EngineLogin(
        new Sender(UUID.randomUUID(), id, null, UUID.randomUUID()),
        SourceChannel.SNMP_TRAP,
        new EngineId("80007ed90501"),
        Instant.EPOCH,
        null,
        new Login("a", "nms", AuthProtocol.SHA_256, PrivacyProtocol.AES_128, KeyExtension.STANDARD),
        new LocalKeys(new byte[32], new byte[16]));
  }
}
