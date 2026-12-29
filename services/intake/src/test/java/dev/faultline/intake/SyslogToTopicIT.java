package dev.faultline.intake;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.awaitility.Awaitility.await;

import dev.faultline.intake.adapter.in.udp.SyslogUdpListener;
import dev.faultline.platform.tenancy.TenantContext;
import dev.faultline.platformtest.LocalService;
import dev.faultline.platformtest.PinnedImages;
import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.header.Header;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.test.context.TestPropertySource;
import tools.jackson.databind.JsonNode;

@TestPropertySource(properties = ListenerTest.NO_ROOM)
@ExtendWith(OutputCaptureExtension.class)
class SyslogToTopicIT extends ListenerTest {

  private static final AtomicInteger NETWORKS = new AtomicInteger(40);

  @Autowired private SyslogUdpListener syslog;

  private String network;
  private String device;
  private UUID tenant;
  private String host;
  private String source;

  @BeforeEach
  void registerTheDevice() throws Exception {
    network = "127.0." + NETWORKS.incrementAndGet() + ".";
    device = network + "90";
    tenant = operator(false);
    host = "nr-" + UUID.randomUUID().toString().substring(0, 8);
    assertThat(setRanges(tenant, List.of(network + "88/30")).status()).isEqualTo(200);
    source = registered(syslog(host, host.toUpperCase(Locale.ROOT), device));
  }

  @AfterEach
  void bringEverythingBack() {
    LocalService.KAFKA.resume();
    setRanges(tenant, List.of());
  }

  @Test
  void f09T01_lineArrivesUnderItsOperatorWithItsFields() throws Exception {
    send(device, line("hello"));

    ConsumerRecord<String, String> stored = next();
    assertThat(stored.key()).isEqualTo(tenant + ":" + source);
    JsonNode event = Calls.JSON.readTree(stored.value());
    JsonNode schema =
        Calls.JSON.readTree(
            PinnedImages.REPOSITORY
                .resolve("contracts/events/intake.raw-event.v4.schema.json")
                .toFile());
    assertThat(event.propertyNames())
        .containsExactlyInAnyOrderElementsOf(schema.get("properties").propertyNames());
    assertThat(event.get("syslog").propertyNames())
        .containsExactlyInAnyOrderElementsOf(
            schema.get("properties").get("syslog").get("properties").propertyNames());
    assertThat(event.get("tenantId").asString()).isEqualTo(tenant.toString());
    assertThat(event.get("sourceId").asString()).isEqualTo(source);
    assertThat(event.get("channel").asString()).isEqualTo("SYSLOG_UDP");
    assertThat(event.get("trust").asString()).isEqualTo("LOW");
    assertThat(event.get("sourceTime").asString()).isEqualTo("2027-01-01T00:00:00Z");
    assertThat(event.get("snmp").isNull()).isTrue();
    assertThat(event.get("syslog").get("host").asString()).isEqualTo(host);
    assertThat(event.get("syslog").get("text").asString()).isEqualTo("hello");
    assertThat(event.get("syslog").get("parse").asString()).isEqualTo("FULL");
    assertThat(event.get("truncated").asBoolean()).isFalse();
    assertThat(stored.headers())
        .extracting(Header::key, header -> new String(header.value(), UTF_8))
        .contains(
            tuple("message_id", event.get("messageId").asString()),
            tuple("tenant_id", tenant.toString()),
            tuple("type", "raw-event"),
            tuple("schema_version", "4"),
            tuple("occurred_at", event.get("receivedAt").asString()));
    assertThat(admin(tenant).get(Calls.SOURCES + "/" + source).body().get("lastEventAt").isNull())
        .isFalse();
  }

  @Test
  void f09T02_oldLineIsReadInTheZoneOfItsSource() throws Exception {
    ZoneId zone = ZoneId.of("Asia/Dhaka");
    String other = host + "-old";
    source =
        registered(
            with(
                syslog(other, other, device),
                Map.of("syslog", Map.of("host", other, "address", device, "zone", zone.getId()))));
    LocalDateTime now = LocalDateTime.now(zone).withNano(0);
    String stamp = DateTimeFormatter.ofPattern("MMM ppd HH:mm:ss", Locale.ENGLISH).format(now);

    send(device, "<34>" + stamp + " " + other + " app[7]: link down");

    JsonNode event = Calls.JSON.readTree(next().value());
    assertThat(Instant.parse(event.get("sourceTime").asString()))
        .isEqualTo(now.atZone(zone).toInstant());
    assertThat(event.get("syslog").get("procId").asString()).isEqualTo("7");
  }

  @Test
  void f09T08_nameOfADeviceFromAnotherAddressEndsInTheQuarantine() throws Exception {
    double before = counted("ADDRESS_MISMATCH");
    String elsewhere = network + "91";
    String spoofed = line("not me");

    send(elsewhere, spoofed);

    await().atMost(Duration.ofSeconds(5)).until(() -> !quarantinedFrom(elsewhere).isEmpty());
    JsonNode kept = quarantinedFrom(elsewhere).getFirst();
    assertThat(kept.get("reason").asString()).isEqualTo("ADDRESS_MISMATCH");
    assertThat(kept.get("address").asString()).isEqualTo(elsewhere);
    assertThat(kept.get("channel").asString()).isEqualTo("SYSLOG_UDP");
    assertThat(kept.get("sample").asString())
        .isEqualTo(HexFormat.of().formatHex(spoofed.getBytes(UTF_8)));
    assertThat(counted("ADDRESS_MISMATCH")).isEqualTo(before + 1);
    nothingArrives();
  }

  @Test
  void unknownHostAndAnAddressThatWasTakenAwayEndInTheQuarantine() throws Exception {
    String stranger = "x" + host;
    send(device, line("who am I").replace(host, stranger));
    send(device, "<34>no header");
    send(device, line("odd").replace(host, stranger + "\u0000\u001B\uD83D\uDE00"));

    await().atMost(Duration.ofSeconds(5)).until(() -> quarantined(stranger).size() == 2);
    assertThat(quarantined(stranger))
        .extracting(kept -> kept.get("reason").asString(), kept -> kept.get("identity").asString())
        .containsExactlyInAnyOrder(
            tuple("UNREGISTERED", stranger), tuple("UNREGISTERED", stranger + "???"));
    assertThat(quarantined("-")).isNotEmpty();

    int before = quarantined(host).size();
    setRanges(tenant, List.of());
    await()
        .atMost(Duration.ofSeconds(10))
        .until(
            () -> {
              send(device, line("too late"));
              TimeUnit.SECONDS.sleep(1);
              return quarantined(host).size() > before;
            });
    assertThat(quarantined(host).getFirst().get("reason").asString()).isEqualTo("UNREGISTERED");
    records.of(source).clear();
    send(device, line("too late"));
    nothingArrives();
  }

  @Test
  void sameNameAtTwoOperatorsStaysApart() throws Exception {
    UUID other = operator(false);
    setRanges(other, List.of(network + "92/30"));
    try {
      String theirs =
          admin(other).made(Calls.SOURCES, syslog(host, host, network + "93")).get("id").asString();
      await()
          .atMost(Duration.ofSeconds(20))
          .until(
              () -> {
                send(network + "93", line("theirs"));
                return records.of(theirs).poll(1, TimeUnit.SECONDS) != null;
              });

      send(device, line("ours"));

      assertThat(Calls.JSON.readTree(next().value()).get("syslog").get("text").asString())
          .isEqualTo("ours");
      assertThat(records.of(source)).isEmpty();
    } finally {
      setRanges(other, List.of());
    }
  }

  @Test
  void addressesGivenToAnotherOperatorAreFreeForItsDevices() throws Exception {
    UUID other = operator(false);
    setRanges(tenant, List.of());
    assertThat(setRanges(other, List.of(network + "88/30")).status()).isEqualTo(200);
    try {
      String theirs =
          admin(other).made(Calls.SOURCES, syslog(host, host, device)).get("id").asString();
      await()
          .atMost(Duration.ofSeconds(20))
          .until(
              () -> {
                send(device, line("moved"));
                return records.of(theirs).poll(1, TimeUnit.SECONDS) != null;
              });
      records.of(source).clear();
      send(device, line("still theirs"));
      nothingArrives();
    } finally {
      setRanges(other, List.of());
    }
  }

  @Test
  void sourceWithAnUnknownZoneStopsNoOther() throws Exception {
    String other = host + "-odd";
    String odd = registered(syslog(other, other, device));
    TenantContext.run(
        tenant,
        () ->
            transactions.executeWithoutResult(
                begun ->
                    database
                        .sql("update event_source set syslog_zone = 'Mars/North' where id = ?")
                        .param(UUID.fromString(odd))
                        .update()));
    assertThat(setRanges(tenant, List.of(network + "88/29")).status()).isEqualTo(200);

    int before = quarantined(other).size();
    await()
        .atMost(Duration.ofSeconds(20))
        .until(
            () -> {
              send(device, line("odd").replace(host, other));
              TimeUnit.SECONDS.sleep(1);
              return quarantined(other).size() > before;
            });
    send(device, line("goes on"));
    assertThat(next().value()).contains("goes on");
  }

  @Test
  void datagramLongerThanTheLimitArrivesCutAndMarked() throws Exception {
    String head = line("");
    send(device, head + "x".repeat(20_000));

    JsonNode event = Calls.JSON.readTree(next().value());

    assertThat(event.get("syslog").get("text").asString()).hasSize(8_192 - head.length());
    assertThat(event.get("truncated").asBoolean()).isTrue();
  }

  @Test
  void emptyDatagramIsIgnoredAndTheNextOneIsRead() throws Exception {
    send(device, "");
    send(device, line("after the empty one"));

    assertThat(Calls.JSON.readTree(next().value()).get("syslog").get("text").asString())
        .isEqualTo("after the empty one");
  }

  @Test
  void lossWhileKafkaIsAwayIsLoggedAndTheListenerGoesOn(CapturedOutput output) throws Exception {
    LocalService.KAFKA.pause();
    send(device, line("lost"));
    await()
        .atMost(Duration.ofSeconds(20))
        .untilAsserted(() -> assertThat(output).contains("events were dropped"));
    assertThat(output).doesNotContain("Exception thrown when sending");

    LocalService.KAFKA.resume();

    await()
        .atMost(Duration.ofSeconds(40))
        .until(
            () -> {
              send(device, line("back"));
              ConsumerRecord<String, String> stored = records.of(source).poll(1, TimeUnit.SECONDS);
              return stored != null && stored.value().contains("back");
            });
  }

  private String registered(Map<String, Object> wanted) throws Exception {
    String id = admin(tenant).made(Calls.SOURCES, wanted).get("id").asString();
    String name = wanted.get("name").toString();
    await()
        .atMost(Duration.ofSeconds(20))
        .until(
            () -> {
              send(device, line("warm up").replace(host, name));
              return records.of(id).poll(1, TimeUnit.SECONDS) != null;
            });
    TimeUnit.MILLISECONDS.sleep(500);
    records.of(id).clear();
    return id;
  }

  private List<JsonNode> quarantinedFrom(String address) {
    return quarantined(host).stream()
        .filter(kept -> kept.get("address").asString().equals(address))
        .toList();
  }

  private String line(String text) {
    return "<34>1 2027-01-01T00:00:00Z " + host + " app - - - " + text;
  }

  private ConsumerRecord<String, String> next() throws InterruptedException {
    ConsumerRecord<String, String> stored = records.of(source).poll(30, TimeUnit.SECONDS);
    assertThat(stored).as("a record on the topic").isNotNull();
    return stored;
  }

  private void nothingArrives() throws InterruptedException {
    assertThat(records.of(source).poll(1, TimeUnit.SECONDS)).isNull();
  }

  private void send(String from, String line) throws IOException {
    byte[] bytes = line.getBytes(UTF_8);
    try (DatagramSocket socket = new DatagramSocket(new InetSocketAddress(from, 0))) {
      socket.send(
          new DatagramPacket(bytes, bytes.length, InetAddress.getLoopbackAddress(), syslog.port()));
    }
  }
}
