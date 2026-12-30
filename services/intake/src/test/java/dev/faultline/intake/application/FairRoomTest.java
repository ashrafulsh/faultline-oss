package dev.faultline.intake.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.InetAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class FairRoomTest {

  private static final InetAddress NOISY = InetAddress.ofLiteral("192.0.2.1");
  private static final InetAddress QUIET = InetAddress.ofLiteral("192.0.2.2");
  private static final InetAddress OTHER = InetAddress.ofLiteral("192.0.2.3");

  private final FairRoom room = new FairRoom("fair-room-test");
  private final List<String> done = new ArrayList<>();

  @Test
  void sendersTakeTurnsAndEachKeepsItsOrder() {
    for (int i = 0; i < 3; i++) {
      offer(NOISY, "noisy " + i);
    }
    offer(QUIET, "quiet 0");
    offer(QUIET, "quiet 1");
    offer(OTHER, "other 0");
    assertThat(room.isEmpty()).isFalse();

    room.open();
    room.close();

    assertThat(done)
        .containsExactly("noisy 0", "quiet 0", "other 0", "noisy 1", "quiet 1", "noisy 2");
    assertThat(room.isEmpty()).isTrue();
    assertThat(room.drops()).isZero();
  }

  @Test
  void aFloodTakesHalfOfTheRoomAndLosesOnlyItsOwnMessages() {
    int fits = (FairRoom.MOST_BYTES / (1_000 + FairRoom.AROUND_ONE) + 1) / 2;
    AtomicInteger noisy = new AtomicInteger();
    for (int i = 0; i < fits + 500; i++) {
      room.offer(NOISY, 1_000, noisy::incrementAndGet);
    }
    assertThat(room.drops()).isEqualTo(500);

    for (int i = 0; i < 1_000; i++) {
      offer(QUIET, "quiet " + i);
    }
    assertThat(room.drops()).isEqualTo(500);

    room.open();
    room.close();

    assertThat(noisy).hasValue(fits);
    assertThat(done).hasSize(1_000);
  }

  @Test
  void roomThatWasTakenIsFreeAgain() {
    room.open();
    for (int i = 0; i < 40; i++) {
      while (!room.isEmpty()) {
        Thread.onSpinWait();
      }
      room.offer(NOISY, FairRoom.MOST_BYTES / 4, () -> done.add("noisy"));
    }
    room.close();

    assertThat(done).hasSize(40);
    assertThat(room.drops()).isZero();
  }

  @Test
  void aMessageThatIsBeingReadStillWaits() throws Exception {
    CountDownLatch begun = new CountDownLatch(1);
    CountDownLatch goOn = new CountDownLatch(1);
    room.offer(
        NOISY,
        1,
        () -> {
          begun.countDown();
          try {
            goOn.await();
          } catch (InterruptedException hurried) {
            Thread.currentThread().interrupt();
          }
        });

    room.open();
    begun.await();
    assertThat(room.isEmpty()).isFalse();

    goOn.countDown();
    room.close();
    assertThat(room.isEmpty()).isTrue();
  }

  @Test
  void aMessageThatFailsStopsNobody() {
    room.offer(
        NOISY,
        1,
        () -> {
          throw new IllegalStateException("broken");
        });
    offer(QUIET, "quiet");

    room.open();
    room.close();

    assertThat(done).containsExactly("quiet");
  }

  @Test
  void whatComesAfterTheEndIsCounted() {
    room.open();
    room.close();

    offer(QUIET, "late");

    assertThat(room.drops()).isEqualTo(1);
    assertThat(done).isEmpty();
  }

  private void offer(InetAddress sender, String name) {
    room.offer(sender, name.length(), () -> done.add(name));
  }
}
