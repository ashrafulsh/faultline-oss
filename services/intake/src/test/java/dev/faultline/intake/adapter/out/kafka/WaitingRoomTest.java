package dev.faultline.intake.adapter.out.kafka;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class WaitingRoomTest {

  private static final int MEGABYTE = 1024 * 1024;

  private final WaitingRoom<Integer> room = new WaitingRoom<>();

  @Test
  void sixtyFourMegabytesWaitAndTheNextOneIsTurnedAway() {
    int taken = 0;
    while (taken < 100 && room.offer(taken, MEGABYTE)) {
      taken++;
    }

    assertThat(taken).isEqualTo(63);
    assertThat(room.next()).isZero();
    assertThat(room.offer(taken, MEGABYTE)).isTrue();
    assertThat(room.offer(taken, MEGABYTE)).isFalse();
  }

  @Test
  void whoWaitsAtTheEndStillComesOutInOrder() {
    room.offer(1, 1);
    room.offer(2, 1);
    room.close();

    assertThat(room.next()).isEqualTo(1);
    assertThat(room.next()).isEqualTo(2);
    assertThat(room.next()).isNull();
  }
}
