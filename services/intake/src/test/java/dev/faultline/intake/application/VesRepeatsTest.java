package dev.faultline.intake.application;

import static org.assertj.core.api.Assertions.assertThat;

import dev.faultline.platformtest.MovingClock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class VesRepeatsTest {

  private static final UUID SOURCE = UUID.randomUUID();
  private static final UUID ONE = UUID.randomUUID();
  private static final UUID TWO = UUID.randomUUID();

  private final MovingClock clock = new MovingClock(Instant.parse("2027-01-01T00:00:00Z"));
  private final VesRepeats repeats = new VesRepeats(clock);

  @Test
  void idIsRememberedOnlyWhenItIsStored() {
    assertThat(repeats.claim(SOURCE, Set.of(ONE))).contains(Set.of(ONE));
    assertThat(repeats.claim(SOURCE, Set.of(ONE))).isEmpty();

    repeats.end(SOURCE, Set.of(ONE), false);
    assertThat(repeats.claim(SOURCE, Set.of(ONE))).contains(Set.of(ONE));

    repeats.end(SOURCE, Set.of(ONE), true);
    assertThat(repeats.claim(SOURCE, Set.of(ONE))).contains(Set.of());
  }

  @Test
  void oneThatIsOnItsWayHoldsTheWholeBatchBackAndClaimsNothing() {
    repeats.claim(SOURCE, Set.of(ONE));

    assertThat(repeats.claim(SOURCE, Set.of(TWO, ONE))).isEmpty();
    assertThat(repeats.claim(SOURCE, Set.of(TWO))).contains(Set.of(TWO));
  }

  @Test
  void newOnesOfAMixedBatchAreClaimed() {
    store(SOURCE, Set.of(ONE));

    assertThat(repeats.claim(SOURCE, Set.of(ONE, TWO))).contains(Set.of(TWO));
  }

  @Test
  void idIsForgottenAfterFifteenMinutes() {
    store(SOURCE, Set.of(ONE));

    clock.advance(Duration.ofMinutes(15).minusSeconds(1));
    assertThat(repeats.claim(SOURCE, Set.of(ONE))).contains(Set.of());
    clock.advance(Duration.ofSeconds(1));
    assertThat(repeats.claim(SOURCE, Set.of(ONE))).contains(Set.of(ONE));
  }

  @Test
  void oldOnesTakeNoMemory() {
    store(SOURCE, Set.of(ONE));
    clock.advance(Duration.ofMinutes(16));
    repeats.forgetTheOld();

    assertThat(repeats.size()).isZero();
  }

  @Test
  void sourceKeepsTheLatestTwentyThousand() {
    store(SOURCE, Set.of(ONE));
    store(SOURCE, many(19_999));
    assertThat(repeats.claim(SOURCE, Set.of(ONE))).contains(Set.of());

    store(SOURCE, Set.of(TWO));

    assertThat(repeats.size()).isEqualTo(20_000);
    assertThat(repeats.claim(SOURCE, Set.of(ONE))).contains(Set.of(ONE));
    assertThat(repeats.claim(SOURCE, Set.of(TWO))).contains(Set.of());
  }

  @Test
  void allSourcesTogetherKeepNoMoreThanTheMemoryAllows() {
    List<UUID> sources = IntStream.range(0, 16).mapToObj(number -> UUID.randomUUID()).toList();
    sources.forEach(source -> store(source, many(20_000)));

    assertThat(repeats.size()).isEqualTo(300_000);
  }

  private void store(UUID source, Set<UUID> ids) {
    assertThat(repeats.claim(source, ids)).contains(ids);
    repeats.end(source, ids, true);
  }

  private static Set<UUID> many(int count) {
    Set<UUID> ids = new LinkedHashSet<>();
    IntStream.range(0, count).forEach(number -> ids.add(new UUID(System.nanoTime(), number)));
    return ids;
  }
}
