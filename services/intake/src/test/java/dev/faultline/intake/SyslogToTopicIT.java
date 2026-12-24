package dev.faultline.intake;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.awaitility.Awaitility.await;

import dev.faultline.intake.adapter.in.udp.SyslogUdpListener;
import dev.faultline.platformtest.LocalService;
import dev.faultline.platformtest.PinnedImages;
import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.time.Duration;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.config.SaslConfigs;
import org.apache.kafka.common.header.Header;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Bean;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.test.context.ContextConfiguration;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(properties = "faultline.syslog.udp-port=0")
@ContextConfiguration(initializers = IntakeServices.class)
@ExtendWith(OutputCaptureExtension.class)
class SyslogToTopicIT {

  private static final String TENANT = "11111111-1111-7111-8111-111111111111";

  @Autowired private SyslogUdpListener listener;
  @Autowired private JsonMapper json;
  @Autowired private Records records;

  @AfterEach
  void bringKafkaBack() {
    LocalService.KAFKA.resume();
  }

  @Test
  void datagramArrivesOnTheTopic() throws Exception {
    send("<34>1 2027-01-01T00:00:00Z demo app - - - hello".getBytes(UTF_8));

    ConsumerRecord<String, String> stored = records.next();
    assertThat(stored.key()).isEqualTo(TENANT + ":dev");
    JsonNode event = json.readTree(stored.value());
    assertThat(event.propertyNames())
        .containsExactlyInAnyOrder(
            "messageId", "tenantId", "receivedAt", "protocol", "rawText", "truncated");
    assertThat(event.propertyNames())
        .containsExactlyInAnyOrderElementsOf(schema().get("properties").propertyNames());
    assertThat(event.get("tenantId").asString()).isEqualTo(TENANT);
    assertThat(event.get("protocol").asString()).isEqualTo("SYSLOG_UDP");
    assertThat(event.get("rawText").asString())
        .isEqualTo("<34>1 2027-01-01T00:00:00Z demo app - - - hello");
    assertThat(event.get("truncated").asBoolean()).isFalse();
    assertThat(stored.headers())
        .extracting(Header::key, header -> new String(header.value(), UTF_8))
        .contains(
            tuple("message_id", event.get("messageId").asString()),
            tuple("tenant_id", TENANT),
            tuple("type", "raw-event"),
            tuple("schema_version", "1"),
            tuple("occurred_at", event.get("receivedAt").asString()));
  }

  @Test
  void datagramLongerThanTheLimitArrivesCutAndMarked() throws Exception {
    send("x".repeat(20_000).getBytes(UTF_8));

    JsonNode event = json.readTree(records.next().value());

    assertThat(event.get("rawText").asString()).hasSize(8_192);
    assertThat(event.get("truncated").asBoolean()).isTrue();
  }

  @Test
  void emptyDatagramIsIgnoredAndTheNextOneIsRead() throws Exception {
    send(new byte[0]);
    send("after the empty one".getBytes(UTF_8));

    assertThat(json.readTree(records.next().value()).get("rawText").asString())
        .isEqualTo("after the empty one");
  }

  @Test
  void lossWhileKafkaIsAwayIsLoggedAndTheListenerGoesOn(CapturedOutput output) throws Exception {
    LocalService.KAFKA.pause();
    send("lost".getBytes(UTF_8));
    await()
        .atMost(Duration.ofSeconds(20))
        .untilAsserted(() -> assertThat(output).contains("events were dropped"));
    assertThat(output).doesNotContain("Exception thrown when sending");

    LocalService.KAFKA.resume();

    await()
        .atMost(Duration.ofSeconds(40))
        .until(
            () -> {
              send("back".getBytes(UTF_8));
              return records.received("back");
            });
  }

  private JsonNode schema() {
    return json.readTree(
        PinnedImages.REPOSITORY
            .resolve("contracts/events/intake.raw-event.v1.schema.json")
            .toFile());
  }

  private void send(byte[] bytes) throws IOException {
    try (DatagramSocket sender = new DatagramSocket()) {
      sender.send(
          new DatagramPacket(
              bytes, bytes.length, InetAddress.getLoopbackAddress(), listener.port()));
    }
  }

  static class Records {

    private final BlockingQueue<ConsumerRecord<String, String>> received =
        new LinkedBlockingQueue<>();

    @KafkaListener(
        topics = "intake.raw-event.v1",
        groupId = "fault-normaliser",
        properties = "sasl.jaas.config=#{__listener.loginOfFault()}")
    void take(ConsumerRecord<String, String> stored) {
      received.add(stored);
    }

    public String loginOfFault() {
      return LocalService.kafka().loginOf("fault").get(SaslConfigs.SASL_JAAS_CONFIG).toString();
    }

    ConsumerRecord<String, String> next() throws InterruptedException {
      ConsumerRecord<String, String> stored = received.poll(30, TimeUnit.SECONDS);
      assertThat(stored).as("a record on the topic").isNotNull();
      return stored;
    }

    boolean received(String text) throws InterruptedException {
      ConsumerRecord<String, String> stored = received.poll(1, TimeUnit.SECONDS);
      return stored != null && stored.value().contains(text);
    }
  }

  @TestConfiguration(proxyBeanMethods = false)
  static class Reader {

    @Bean
    Records records() {
      return new Records();
    }
  }
}
