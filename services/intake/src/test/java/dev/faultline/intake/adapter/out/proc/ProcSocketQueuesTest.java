package dev.faultline.intake.adapter.out.proc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import dev.faultline.intake.application.FairRoom;
import java.io.IOException;
import java.net.InetAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ProcSocketQueuesTest {

  private static final Instant START = Instant.parse("2026-12-29T10:00:00Z");

  @TempDir private Path net;
  private final Clock clock = mock();
  private final FairRoom room = new FairRoom("test");
  private ProcSocketQueues queues;

  @BeforeEach
  void start() throws IOException {
    waiting("udp", 5514, 0);
    waiting("udp6", 1162, 0);
    at(0);
    queues = new ProcSocketQueues(net, clock);
    queues.watch(1162, room);
    queues.watch(5514, room);
  }

  @Test
  void theLastLookWithEverySocketEmptyIsKept() throws IOException {
    waiting("udp", 5514, 0);
    waiting("udp6", 1162, 0);
    at(3);
    assertThat(queues.emptyAt()).isEqualTo(START.plusSeconds(3));

    waiting("udp6", 1162, 900);
    at(8);
    assertThat(queues.emptyAt()).isEqualTo(START.plusSeconds(3));

    waiting("udp6", 1162, 0);
    at(9);
    assertThat(queues.emptyAt()).isEqualTo(START.plusSeconds(9));
  }

  @Test
  void aMessageThatWaitsForItsTurnIsNotReadYet() {
    room.offer(InetAddress.ofLiteral("192.0.2.1"), 10, () -> {});
    at(3);
    assertThat(queues.emptyAt()).isEqualTo(START);

    room.open();
    room.close();

    assertThat(queues.emptyAt()).isEqualTo(START.plusSeconds(3));
  }

  @Test
  void whatTheRoomRefusesCountsAsADrop() throws IOException {
    row("udp", 5514, 0, 7);
    room.offer(InetAddress.ofLiteral("192.0.2.1"), Integer.MAX_VALUE / 2, () -> {});

    assertThat(queues.drops()).isEqualTo(8);
  }

  @Test
  void aSocketNobodyCanSeeIsNotCalledEmpty() throws IOException {
    Files.delete(net.resolve("udp6"));
    at(3);

    assertThat(queues.emptyAt()).isEqualTo(START);
  }

  @Test
  void f10T09_aPortInNeitherTableStopsTheStart() {
    assertThatThrownBy(() -> queues.watch(162, room))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageStartingWith("cannot see socket drops");
  }

  @Test
  void dropsOfAllPortsAddUpAlsoWhenASocketIsOpenedAgain() throws IOException {
    row("udp", 5514, 0, 7);
    row("udp6", 1162, 0, 1_717);
    assertThat(queues.drops()).isEqualTo(1_724);
    assertThat(queues.drops()).isEqualTo(1_724);

    Files.delete(net.resolve("udp6"));
    assertThat(queues.drops()).isEqualTo(1_724);
    row("udp6", 1162, 0, 0);
    queues.watch(1162, room);
    row("udp6", 1162, 0, 3);

    assertThat(queues.drops()).isEqualTo(1_727);
  }

  @Test
  void aMachineWithoutTheseFilesIsNeverCalledEmpty() throws IOException {
    Files.delete(net.resolve("udp"));
    Files.delete(net.resolve("udp6"));
    at(3);

    assertThat(queues.emptyAt()).isEqualTo(START);
  }

  private void at(int seconds) {
    when(clock.instant()).thenReturn(START.plusSeconds(seconds));
  }

  private void waiting(String file, int port, int bytes) throws IOException {
    row(file, port, bytes, 0);
  }

  private void row(String file, int port, int bytes, int drops) throws IOException {
    Files.writeString(
        net.resolve(file),
        "  sl  local_address\n  12: 00000000:%04X 00000000:0000 07 00000000:%08X 00:0 0 0 0 1 2 0 %d\n"
            .formatted(port, bytes, drops));
  }
}
