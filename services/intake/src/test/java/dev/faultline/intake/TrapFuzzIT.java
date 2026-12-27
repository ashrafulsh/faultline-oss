package dev.faultline.intake;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import dev.faultline.intake.NetSnmp.Signer;
import dev.faultline.intake.domain.Rejection;
import io.micrometer.core.instrument.Counter;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.time.Duration;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

class TrapFuzzIT extends ListenerTest {

  private static final int DATAGRAMS = 100_000;
  private static final int BURST = 500;

  @Test
  void hundredThousandWildDatagramsHarmNothing() throws Exception {
    String engine = engine();
    String source = source(admin(operator(false)), profile("Core routers"), engine);
    byte[] good = Signer.standard(engine).linkDown(1, 1_000);
    arrives(source, good);
    List<byte[]> seeds =
        List.of(
            good,
            Signer.standard(engine).trap("noAuthNoPriv", 1, 1_000, NetSnmp.IF_INDEX, "i", "7"),
            NetSnmp.version2c("invented-community"));
    Random random = new Random(8);
    long heap = heapInUse();
    double before = answered();

    try (DatagramSocket sender = new DatagramSocket()) {
      for (int sent = 0; sent < DATAGRAMS; sent++) {
        byte[] wild = wild(random, seeds);
        sender.send(
            new DatagramPacket(
                wild, wild.length, InetAddress.getLoopbackAddress(), listener.port()));
        if (sent % BURST == BURST - 1) {
          double wanted = before + sent + 1;
          await()
              .atMost(Duration.ofSeconds(20))
              .pollInterval(Duration.ofMillis(2))
              .until(() -> answered() >= wanted);
        }
      }
    }

    assertThat(answered()).isEqualTo(before + DATAGRAMS);
    assertThat(heapInUse() - heap).isLessThan(32L * 1024 * 1024);
    records.of(source).clear();
    arrives(source, good);
  }

  @Test
  void namesAndLengthsThatLieAreRefused() throws Exception {
    byte[] longEngine = Signer.standard("80007ed905" + "ab".repeat(27)).linkDown(1, 1_000);
    byte[] twoGigabytes = HexFormat.of().parseHex("30847fffffff020103300e0201");
    byte[] notClosed = HexFormat.of().parseHex("3080020103");
    byte[] empty = {0};

    double before = answered();
    send(longEngine, twoGigabytes, notClosed, empty);

    await()
        .atMost(Duration.ofSeconds(5))
        .untilAsserted(() -> assertThat(answered()).isEqualTo(before + 4));
    assertThat(listener.isRunning()).isTrue();
  }

  private static byte[] wild(Random random, List<byte[]> seeds) {
    if (random.nextInt(4) == 0) {
      byte[] noise = new byte[random.nextInt(1, 1_500)];
      random.nextBytes(noise);
      return noise;
    }
    byte[] seed = seeds.get(random.nextInt(seeds.size())).clone();
    for (int changes = random.nextInt(1, 6); changes > 0; changes--) {
      seed[random.nextInt(seed.length)] = (byte) random.nextInt(256);
    }
    return random.nextInt(3) == 0 ? Arrays.copyOf(seed, random.nextInt(1, seed.length + 40)) : seed;
  }

  private double answered() {
    double rejected =
        Arrays.stream(Rejection.values()).mapToDouble(one -> counted(one.word())).sum();
    Counter discovery = metrics.find("faultline.intake.discovery").counter();
    Counter received =
        metrics.find("faultline.intake.received").tag("channel", "SNMP_TRAP").counter();
    return rejected
        + (discovery == null ? 0 : discovery.count())
        + (received == null ? 0 : received.count());
  }

  private static long heapInUse() {
    System.gc();
    return Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory();
  }
}
