package dev.faultline.intake.adapter.out.proc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.IOException;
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
  private ProcSocketQueues queues;

  @BeforeEach
  void start() {
    at(0);
    queues = new ProcSocketQueues(net, clock);
    queues.watch(1162);
    queues.watch(5514);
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
  void aSocketNobodyCanSeeIsNotCalledEmpty() throws IOException {
    waiting("udp", 5514, 0);
    at(3);

    assertThat(queues.emptyAt()).isEqualTo(START);
  }

  @Test
  void aMachineWithoutTheseFilesIsNeverCalledEmpty() {
    at(3);

    assertThat(queues.emptyAt()).isEqualTo(START);
  }

  private void at(int seconds) {
    when(clock.instant()).thenReturn(START.plusSeconds(seconds));
  }

  private void waiting(String file, int port, int bytes) throws IOException {
    Files.writeString(
        net.resolve(file),
        "  sl  local_address\n  12: 00000000:%04X 00000000:0000 07 00000000:%08X 00:0 0 0 0 1 2 0 0\n"
            .formatted(port, bytes));
  }
}
