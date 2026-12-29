package dev.faultline.intake;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import dev.faultline.intake.NetSnmp.Informer;
import dev.faultline.intake.adapter.in.udp.SyslogUdpListener;
import dev.faultline.intake.application.Accounts;
import dev.faultline.platformtest.LocalService;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.JsonNode;

class SpoolIT extends ListenerTest {

  private static final String DEVICE = "127.0.91.90";
  private static final int EVENTS = 20_000;

  @Autowired private Accounts accounts;
  @Autowired private SyslogUdpListener syslog;

  @AfterEach
  void bringKafkaBack() {
    LocalService.KAFKA.resume();
  }

  @Test
  void f10T11_informIsAnsweredFromTheDiskAndArrivesWhenKafkaIsBack() throws Exception {
    UUID tenant = operator(false);
    Calls admin = admin(tenant);
    String login = admin.made(Calls.PROFILES, profile("Core routers")).get("id").asString();
    JsonNode made = admin.made(Calls.SOURCES, inform("NR-AGG-03", login));
    String source = made.get("id").asString();
    Informer device = new Informer(made.get("informUser").asString());
    assertThat(device.isAnswered(listener.port(), 5, 2)).isTrue();
    assertThat(records.of(source).poll(20, TimeUnit.SECONDS)).isNotNull();
    records.of(source).clear();

    LocalService.KAFKA.pause();
    assertThat(device.isAnswered(listener.port(), 0, 15)).isTrue();
    assertThat(records.of(source)).isEmpty();
    LocalService.KAFKA.resume();

    assertThat(records.of(source).poll(30, TimeUnit.SECONDS)).isNotNull();
  }

  @Test
  void f10T02_nothingIsLostAndTheOrderStaysWhenKafkaIsAwayForHalfAMinute() throws Exception {
    UUID tenant = operator(false);
    setRanges(tenant, List.of("127.0.91.88/30"));
    String host = "nr-" + UUID.randomUUID().toString().substring(0, 8);
    String source =
        admin(tenant).made(Calls.SOURCES, syslog(host, host, DEVICE)).get("id").asString();
    await()
        .atMost(Duration.ofSeconds(20))
        .until(
            () -> {
              send(host, -1, 0);
              return records.of(source).poll(1, TimeUnit.SECONDS) != null;
            });
    TimeUnit.MILLISECONDS.sleep(500);
    records.of(source).clear();

    send(host, 0, 2_000);
    LocalService.KAFKA.pause();
    long back = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
    send(host, 2_000, EVENTS - 2_000);
    TimeUnit.NANOSECONDS.sleep(back - System.nanoTime());
    LocalService.KAFKA.resume();
    send(host, EVENTS - 2_000, EVENTS);

    await()
        .atMost(Duration.ofSeconds(60))
        .pollInterval(Duration.ofMillis(500))
        .until(() -> numbers(source).stream().distinct().count() == EVENTS);
    assertThat(numbers(source).stream().distinct().toList()).isSorted();
    await()
        .atMost(Duration.ofSeconds(20))
        .untilAsserted(
            () -> {
              accounts.flush();
              assertThat(sum(tenant, source, "spooled")).isZero();
              assertThat(sum(tenant, source, "received"))
                  .isGreaterThanOrEqualTo(EVENTS)
                  .isEqualTo(sum(tenant, source, "published") + sum(tenant, source, "folded"));
            });
    setRanges(tenant, List.of());
  }

  @ParameterizedTest
  @ValueSource(ints = {6, 10})
  void f10T13_whatWasOnItsWayWhenKafkaFellSilentArrivesInTheOrderOfEachSource(int away)
      throws Exception {
    UUID tenant = operator(false);
    setRanges(tenant, List.of("127.0.91.88/30"));
    Calls admin = admin(tenant);
    Map<String, Talker> devices = new LinkedHashMap<>();
    for (int i = 0; i < 3; i++) {
      String host = "nr-" + UUID.randomUUID().toString().substring(0, 8);
      String device = "127.0.91." + (89 + i);
      String source = admin.made(Calls.SOURCES, syslog(host, host, device)).get("id").asString();
      await()
          .atMost(Duration.ofSeconds(20))
          .until(
              () -> {
                new Talker(device, syslog.port(), host, 1).talk(-1, 0);
                return records.of(source).poll(1, TimeUnit.SECONDS) != null;
              });
      devices.put(source, new Talker(device, syslog.port(), host, 700));
    }
    TimeUnit.MILLISECONDS.sleep(500);
    devices.keySet().forEach(source -> records.of(source).clear());

    devices.values().forEach(Talker::start);
    TimeUnit.SECONDS.sleep(2);
    LocalService.KAFKA.pause();
    TimeUnit.SECONDS.sleep(away);
    LocalService.KAFKA.resume();
    TimeUnit.SECONDS.sleep(2);

    for (Map.Entry<String, Talker> device : devices.entrySet()) {
      int sent = device.getValue().end().size();
      await()
          .atMost(Duration.ofSeconds(30))
          .pollInterval(Duration.ofMillis(500))
          .until(() -> numbers(device.getKey()).stream().distinct().count() == sent);
      assertThat(numbers(device.getKey()).stream().distinct().toList()).isSorted();
    }
    setRanges(tenant, List.of());
  }

  private List<Integer> numbers(String source) {
    return records.of(source).stream()
        .map(ConsumerRecord::value)
        .map(value -> Calls.JSON.readTree(value).get("syslog").get("text").asString())
        .map(Integer::valueOf)
        .toList();
  }

  private void send(String host, int from, int to) {
    new Talker(DEVICE, syslog.port(), host, 2_500).talk(from, to);
  }

  private long sum(UUID tenant, String source, String bucket) {
    Instant now = Instant.now().truncatedTo(ChronoUnit.MINUTES);
    return admin(tenant)
        .get(
            "/api/intake/v1/accounting?from=%s&to=%s&sourceId=%s"
                .formatted(now.minusSeconds(600), now.plusSeconds(120), source))
        .body()
        .valueStream()
        .mapToLong(line -> line.get(bucket).asLong())
        .sum();
  }
}
