package dev.faultline.intake;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import dev.faultline.intake.adapter.in.snmp.TrapListener;
import dev.faultline.platformtest.LocalService;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.config.SaslConfigs;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.kafka.annotation.KafkaListener;
import tools.jackson.databind.JsonNode;

@Import(ListenerTest.Reader.class)
abstract class ListenerTest extends RegistryTest {

  static final String QUARANTINE = "/api/intake/v1/quarantine";

  @Autowired TrapListener listener;
  @Autowired Records records;
  @Autowired MeterRegistry metrics;

  String source(Calls admin, Map<String, Object> profile, String engine) {
    String login = admin.made(Calls.PROFILES, profile).get("id").asString();
    return admin.made(Calls.SOURCES, trap("NR-AGG-03", login, engine)).get("id").asString();
  }

  String sender = "127.0.0.1";

  void send(byte[]... messages) throws IOException {
    NetSnmp.send(sender, listener.port(), messages);
  }

  JsonNode arrives(String source, byte[] message) throws Exception {
    double before = notKnownYet();
    send(message);
    ConsumerRecord<String, String> stored = records.of(source).poll(1, TimeUnit.SECONDS);
    for (int tries = 0; stored == null && tries < 20; tries++) {
      if (notKnownYet() > before) {
        before = notKnownYet();
        send(message);
      }
      stored = records.of(source).poll(1, TimeUnit.SECONDS);
    }
    assertThat(stored).as("an event of source " + source).isNotNull();
    return Calls.JSON.readTree(stored.value());
  }

  private double notKnownYet() {
    return counted("UNKNOWN_ENGINE") + counted("UNKNOWN_USER") + counted("UNREGISTERED");
  }

  void isRejected(String reason, String source, byte[] message) throws Exception {
    double before = counted(reason);
    send(message);
    await()
        .atMost(Duration.ofSeconds(5))
        .untilAsserted(() -> assertThat(counted(reason)).isEqualTo(before + 1));
    assertThat(records.of(source).poll(300, TimeUnit.MILLISECONDS)).isNull();
  }

  void isSoonRejected(String reason, String source, byte[] message) throws Exception {
    await()
        .atMost(Duration.ofSeconds(10))
        .until(
            () -> {
              double before = counted(reason);
              send(message);
              TimeUnit.MILLISECONDS.sleep(200);
              return counted(reason) > before;
            });
    records.of(source).clear();
    isRejected(reason, source, message);
  }

  double counted(String reason) {
    Counter counter =
        metrics.find("faultline.intake.rejected").tag("reason", reason.toLowerCase()).counter();
    return counter == null ? 0 : counter.count();
  }

  List<JsonNode> quarantined(String identity) {
    return platform()
        .get(QUARANTINE + "?limit=200")
        .body()
        .get("items")
        .valueStream()
        .filter(item -> item.get("identity").asString().startsWith(identity))
        .toList();
  }

  static class Records {

    private final Map<String, BlockingQueue<ConsumerRecord<String, String>>> perSource =
        new ConcurrentHashMap<>();

    @KafkaListener(
        topics = "intake.raw-event.v3",
        groupId = "fault-normaliser",
        properties = "sasl.jaas.config=#{__listener.loginOfFault()}")
    void take(ConsumerRecord<String, String> stored) {
      of(stored.key().substring(stored.key().indexOf(':') + 1)).add(stored);
    }

    public String loginOfFault() {
      return LocalService.kafka().loginOf("fault").get(SaslConfigs.SASL_JAAS_CONFIG).toString();
    }

    BlockingQueue<ConsumerRecord<String, String>> of(String source) {
      return perSource.computeIfAbsent(source, first -> new LinkedBlockingQueue<>());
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
