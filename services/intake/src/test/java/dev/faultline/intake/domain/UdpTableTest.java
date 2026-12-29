package dev.faultline.intake.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class UdpTableTest {

  private static final String TITLE =
      "   sl  local_address         remote_address        st tx_queue rx_queue tr tm->when retrnsmt"
          + "   uid  timeout inode ref pointer drops";
  private static final String TRAPS =
      " 1234: 00000000000000000000000000000000:048A 00000000000000000000000000000000:0000 07"
          + " 00000000:0000C350 00:00000000 00000000  1000        0 41234 2 0000000000000000 1717";
  private static final String SYSLOG =
      "  77: 0A00D30A:158A 00000000:0000 07 00000000:00000000 00:00000000 00000000  1000        0"
          + " 41235 2 0000000000000000 0";

  @Test
  void waitingBytesAndDropsAreReadPerPort() {
    UdpTable table = UdpTable.of(List.of(TITLE, TRAPS, SYSLOG));

    assertThat(table.sockets())
        .containsExactly(new UdpTable.Socket(1162, 50_000, 1_717), new UdpTable.Socket(5514, 0, 0));
  }

  @Test
  void aPortIsEmptyOnlyWhenItIsThereAndNothingWaits() {
    UdpTable table = UdpTable.of(List.of(TITLE, TRAPS, SYSLOG));

    assertThat(table.isEmptyAt(Set.of(5514))).isTrue();
    assertThat(table.isEmptyAt(Set.of(1162, 5514))).isFalse();
    assertThat(table.isEmptyAt(Set.of(5514, 9))).isFalse();
  }

  @Test
  void linesOfAnotherShapeAreLeftOut() {
    assertThat(UdpTable.of(List.of(TITLE, "", "broken", " 1: zz:048A a b c d")).sockets())
        .isEmpty();
  }
}
