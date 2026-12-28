package dev.faultline.intake.adapter.in.ves;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class BodyRoomTest {

  private static final UUID VELDMARK = UUID.randomUUID();
  private static final UUID OSTREL = UUID.randomUUID();

  private final BodyRoom room = new BodyRoom();

  @Test
  void oneOperatorCannotTakeTheRoomOfTheOthers() {
    assertThat(room.take(VELDMARK, 64)).isTrue();
    assertThat(room.take(VELDMARK, 1)).isFalse();
    assertThat(room.take(OSTREL, 1)).isTrue();

    room.giveBack(VELDMARK, 16);
    assertThat(room.take(VELDMARK, 17)).isFalse();
    assertThat(room.take(VELDMARK, 16)).isTrue();
  }

  @Test
  void allTogetherHaveSixteenMebibytes() {
    IntStream.range(0, 4).forEach(one -> assertThat(room.take(UUID.randomUUID(), 64)).isTrue());

    assertThat(room.take(OSTREL, 1)).isFalse();
  }

  @Test
  void whoGaveEverythingBackIsForgotten() {
    room.take(VELDMARK, 3);
    room.giveBack(VELDMARK, 3);

    assertThat(room.operators()).isZero();
    IntStream.range(0, 4).forEach(one -> assertThat(room.take(UUID.randomUUID(), 64)).isTrue());
  }
}
