package dev.faultline.trapgen;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.snmp4j.PDU;
import org.snmp4j.asn1.BER;
import org.snmp4j.asn1.BERInputStream;
import org.snmp4j.smi.Integer32;
import org.snmp4j.smi.OctetString;

class TrapgenTest {

  private static final long SECOND = TimeUnit.SECONDS.toNanos(1);

  @Test
  void theScheduleHasNoDriftAndDoesNotOverflow() {
    Schedule schedule = new Schedule(3);

    assertThat(schedule.dueAt(3)).isEqualTo(SECOND);
    assertThat(schedule.dueAt(3_000_001)).isEqualTo(1_000_000 * SECOND + SECOND / 3);
    assertThat(new Schedule(80_000).dueAt(80_000L * 86_400)).isEqualTo(86_400 * SECOND);
  }

  @Test
  void moreThanOneInAHundredLateMeansThatTheToolFellBehind() {
    Schedule schedule = new Schedule(1_000);
    for (int i = 0; i < 1_000; i++) {
      schedule.sent(i, schedule.dueAt(i) + (i < 10 ? SECOND : 0));
    }
    assertThat(schedule.isKept()).isTrue();

    schedule.sent(1_000, schedule.dueAt(1_000) + SECOND);

    assertThat(schedule.isKept()).isFalse();
  }

  @Test
  void eachTrapCanBeReadAndCarriesItsNumber() throws Exception {
    BERInputStream message =
        new BERInputStream(ByteBuffer.wrap(new Traps("invented", 10).trap(4_711)));
    BER.decodeHeader(message, new BER.MutableByte());
    new Integer32().decodeBER(message);
    OctetString community = new OctetString();
    community.decodeBER(message);
    PDU pdu = new PDU();
    pdu.decodeBER(message);

    assertThat(community).hasToString("invented");
    assertThat(pdu.getType()).isEqualTo(PDU.TRAP);
    assertThat(pdu.getVariable(Traps.NUMBER).toLong()).isEqualTo(4_711);
  }

  @Test
  void theSinkCountsWhatWasSent() throws Exception {
    try (Sink sink = new Sink(0)) {
      CompletableFuture<Long> counted =
          CompletableFuture.supplyAsync(
              () -> {
                try {
                  return sink.countUntilQuiet(Duration.ofMillis(500));
                } catch (IOException broken) {
                  throw new UncheckedIOException(broken);
                }
              });

      Schedule schedule =
          Trapgen.run(
              new InetSocketAddress(InetAddress.getLoopbackAddress(), sink.port()), 1_000, 500);

      assertThat(schedule.sent()).isEqualTo(500);
      assertThat(counted.get(10, TimeUnit.SECONDS) + sink.dropped()).isEqualTo(500);
    }
  }

  @Test
  void droppedDatagramsAreReadFromTheTableOfTheSystem() {
    String table =
        """
          sl  local_address rem_address   st tx_queue rx_queue tr tm->when retrnsmt   uid  timeout inode ref pointer drops
         100: 00000000:52A8 00000000:0000 07 00000000:00000000 00:00000000 00000000  1000        0 1 2 0 17
         101: 00000000:0044 0100007F:52A8 07 00000000:00000000 00:00000000 00000000  1000        0 1 2 0 99
        """;

    assertThat(Sink.dropped(21_160, table)).isEqualTo(17);
  }
}
