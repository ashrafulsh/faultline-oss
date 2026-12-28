package dev.faultline.intake.application;

import static org.assertj.core.api.Assertions.assertThat;

import dev.faultline.platformtest.MovingClock;
import java.time.Duration;
import java.time.Instant;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class WrongSecretsTest {

  private static final String USER = "flinvented00";
  private static final String HERE = "10.211.7.10";

  private final MovingClock clock = new MovingClock(Instant.parse("2027-01-01T00:00:00Z"));
  private final WrongSecrets wrong = new WrongSecrets(clock);

  @Test
  void fifthWrongSecretClosesTheDoorForAMinute() {
    fail(USER, HERE, 4);
    assertThat(wrong.secondsToWait(USER, HERE)).isZero();

    fail(USER, HERE, 1);

    assertThat(wrong.secondsToWait(USER, HERE)).isEqualTo(60);
    clock.advance(Duration.ofMillis(59_500));
    assertThat(wrong.secondsToWait(USER, HERE)).isEqualTo(1);
    clock.advance(Duration.ofMillis(500));
    assertThat(wrong.secondsToWait(USER, HERE)).isZero();
    fail(USER, HERE, 4);
    assertThat(wrong.secondsToWait(USER, HERE)).isZero();
  }

  @Test
  void otherAddressesAndUsersGoOn() {
    fail(USER, HERE, 5);

    assertThat(wrong.secondsToWait(USER, "10.211.7.11")).isZero();
    assertThat(wrong.secondsToWait("flinvented01", HERE)).isZero();
  }

  @Test
  void rightSecretBeginsAnewAndSoDoesAMinuteWithoutAWrongOne() {
    fail(USER, HERE, 4);
    wrong.right(USER, HERE);
    fail(USER, HERE, 4);
    assertThat(wrong.secondsToWait(USER, HERE)).isZero();

    clock.advance(Duration.ofSeconds(60));
    fail(USER, HERE, 4);
    assertThat(wrong.secondsToWait(USER, HERE)).isZero();
  }

  @Test
  void manyAddressesTakeNoMoreThanTheirMemory() {
    IntStream.range(0, 10_001).forEach(number -> fail(USER, "address " + number, 5));

    assertThat(wrong.size()).isEqualTo(10_000);
    assertThat(wrong.secondsToWait(USER, "address 0")).isZero();
    assertThat(wrong.secondsToWait(USER, "address 10000")).isEqualTo(60);
  }

  private void fail(String user, String address, int times) {
    IntStream.range(0, times).forEach(number -> wrong.wrong(user, address));
  }
}
