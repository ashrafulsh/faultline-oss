package dev.faultline.intake;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import dev.faultline.intake.adapter.in.udp.SyslogUdpListener;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;

@TestPropertySource(
    properties = {
      "faultline.fair-share.per-second=500",
      "faultline.fair-share.ves-per-second=200",
      "faultline.fair-share.unregistered-per-second=100"
    })
class FairShareIT extends ListenerTest {

  private static final Pattern NUMBER = Pattern.compile("\"text\":\"(\\d+)\"");
  private static final int QUIET = 100;
  private static final int SECONDS = 8;

  private record Device(
      String address, String host, String source, Map<Integer, Instant> arrived) {}

  @Autowired private SyslogUdpListener syslog;

  private UUID tenant;

  @BeforeEach
  void openTheRange() {
    tenant = operator(false);
    assertThat(setRanges(tenant, List.of("127.0.95.0/28")).status()).isEqualTo(200);
  }

  @AfterEach
  void closeTheRange() {
    setRanges(tenant, List.of());
  }

  @Test
  void f10T05_oneFloodingDeviceDelaysNobodyElse() throws Exception {
    Device noisy = device(1);
    List<Device> others = IntStream.range(2, 11).mapToObj(this::device).toList();
    waitUntilKnown(device(11));
    List<Talker> talkers =
        others.stream().map(one -> talker(one, QUIET)).map(Talker::start).toList();
    Talker flood = talker(noisy, 20_000).start();

    TimeUnit.SECONDS.sleep(SECONDS);
    flood.end();
    for (int i = 0; i < others.size(); i++) {
      List<Instant> sent = talkers.get(i).end();
      Map<Integer, Instant> arrived = others.get(i).arrived();
      assertThat(sent).hasSizeGreaterThan(QUIET * (SECONDS - 2));
      await()
          .atMost(Duration.ofSeconds(5))
          .untilAsserted(() -> assertThat(arrived).hasSize(sent.size()));
      List<Duration> waits =
          IntStream.range(0, sent.size())
              .mapToObj(n -> Duration.between(sent.get(n), arrived.get(n)))
              .sorted()
              .toList();
      assertThat(waits.get(waits.size() * 95 / 100)).isLessThan(Duration.ofSeconds(1));
    }
    assertThat(noisy.arrived().size())
        .as("the burst and the share, not the flood")
        .isBetween(5_000, 5_000 + 500 * (SECONDS + 10));
    await()
        .atMost(Duration.ofSeconds(25))
        .untilAsserted(
            () -> {
              assertThat(sum(noisy, "spooled")).isGreaterThan(5_000);
              for (Device one : others) {
                assertThat(sum(one, "received")).isEqualTo(one.arrived().size());
                assertThat(sum(one, "dropped")).isZero();
              }
            });
    assertThat(sum(noisy, "dropped")).isZero();
  }

  @Test
  void unknownSendersTogetherHaveOneShare() throws Exception {
    double over = counted("UNREGISTERED_LIMIT");
    double known = counted("UNREGISTERED");
    byte[] line = "<187>1 2027-01-01T00:00:00Z nobody app - - - 1".getBytes(StandardCharsets.UTF_8);
    try (DatagramSocket socket =
        new DatagramSocket(new InetSocketAddress(InetAddress.getByName("127.0.95.14"), 0))) {
      for (int i = 0; i < 400; i++) {
        socket.send(
            new DatagramPacket(
                line, line.length, InetAddress.getByName("127.0.0.1"), syslog.port()));
      }
    }

    await()
        .atMost(Duration.ofSeconds(5))
        .untilAsserted(
            () ->
                assertThat(counted("UNREGISTERED_LIMIT") - over + counted("UNREGISTERED") - known)
                    .isEqualTo(400));
    assertThat(counted("UNREGISTERED") - known).isBetween(100.0, 250.0);
  }

  private void waitUntilKnown(Device madeLast) {
    await()
        .atMost(Duration.ofSeconds(10))
        .pollInterval(Duration.ofMillis(100))
        .until(
            () -> {
              talker(madeLast, QUIET).talk(0, 1);
              return !madeLast.arrived().isEmpty();
            });
  }

  private Talker talker(Device one, int perSecond) {
    return new Talker(one.address(), syslog.port(), one.host(), perSecond);
  }

  private Device device(int number) {
    String address = "127.0.95." + number;
    String host = "nr-" + UUID.randomUUID().toString().substring(0, 8);
    String source =
        admin(tenant).made(Calls.SOURCES, syslog(host, host, address)).get("id").asString();
    Device device = new Device(address, host, source, new ConcurrentHashMap<>());
    records.watch(
        source,
        value -> {
          Instant now = Instant.now();
          Matcher found = NUMBER.matcher(value);
          assertThat(found.find()).isTrue();
          device.arrived().putIfAbsent(Integer.valueOf(found.group(1)), now);
        });
    return device;
  }

  private long sum(Device one, String bucket) {
    Instant minute = Instant.now().truncatedTo(ChronoUnit.MINUTES);
    return admin(tenant)
        .get(
            "/api/intake/v1/accounting?from=%s&to=%s&sourceId=%s"
                .formatted(minute.minusSeconds(300), minute.plusSeconds(120), one.source()))
        .body()
        .valueStream()
        .mapToLong(line -> line.get(bucket).asLong())
        .sum();
  }
}
