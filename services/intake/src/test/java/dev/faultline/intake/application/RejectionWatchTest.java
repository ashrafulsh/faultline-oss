package dev.faultline.intake.application;

import static org.assertj.core.api.Assertions.assertThat;

import dev.faultline.intake.domain.AuthProtocol;
import dev.faultline.intake.domain.EngineId;
import dev.faultline.intake.domain.EngineLogin;
import dev.faultline.intake.domain.KeyExtension;
import dev.faultline.intake.domain.LocalKeys;
import dev.faultline.intake.domain.Login;
import dev.faultline.intake.domain.PrivacyProtocol;
import dev.faultline.intake.domain.Rejection;
import dev.faultline.intake.domain.Sender;
import dev.faultline.intake.domain.SourceChannel;
import dev.faultline.platformtest.MovingClock;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class RejectionWatchTest {

  private final MovingClock clock = new MovingClock(Instant.parse("2027-01-01T00:00:00Z"));
  private final RejectionWatch watch = new RejectionWatch(clock, new SimpleMeterRegistry());
  private final EngineLogin device = device("80007ed90501");

  @ParameterizedTest
  @CsvSource({"BAD_DIGEST, 11, 60", "NOT_IN_WINDOW, 20, 300"})
  void deviceIsSuspectFromTheLimitUntilTheTimeIsOver(Rejection reason, int limit, int seconds) {
    reject(device, reason, limit - 1);
    reject(device("80007ed90502"), reason, 1);
    assertThat(watch.suspects(reason)).isZero();

    reject(device, reason, 1);
    assertThat(watch.suspects(reason)).isEqualTo(1);

    clock.advance(Duration.ofSeconds(seconds - 1));
    assertThat(watch.suspects(reason)).isEqualTo(1);
    clock.advance(Duration.ofSeconds(1));
    assertThat(watch.suspects(reason)).isZero();
  }

  @Test
  void rejectionsFarApartMakeNoSuspect() {
    for (int time = 0; time < 60; time++) {
      reject(device, Rejection.NOT_IN_WINDOW, 1);
      clock.advance(Duration.ofSeconds(16));
    }

    assertThat(watch.suspects(Rejection.NOT_IN_WINDOW)).isZero();
  }

  @Test
  void forgottenDeviceStartsAnew() {
    reject(device, Rejection.NOT_IN_WINDOW, 20);

    watch.forget(device.sender().source());

    assertThat(watch.suspects(Rejection.NOT_IN_WINDOW)).isZero();
  }

  @Test
  void otherReasonsAreNotWatched() {
    reject(device, Rejection.DECRYPT, 100);

    assertThat(watch.suspects(Rejection.DECRYPT)).isZero();
  }

  private void reject(EngineLogin login, Rejection reason, int times) {
    for (int time = 0; time < times; time++) {
      watch.rejected(login.sender(), reason);
    }
  }

  private static EngineLogin device(String engine) {
    return new EngineLogin(
        new Sender(UUID.randomUUID(), UUID.randomUUID(), null, UUID.randomUUID()),
        SourceChannel.SNMP_TRAP,
        new EngineId(engine),
        Instant.EPOCH,
        null,
        new Login("a", "nms", AuthProtocol.SHA_256, PrivacyProtocol.AES_128, KeyExtension.STANDARD),
        new LocalKeys(new byte[32], new byte[16]));
  }
}
