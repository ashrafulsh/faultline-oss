package dev.faultline.intake;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import dev.faultline.platform.Uuid7;
import dev.faultline.platform.messaging.Headers;
import dev.faultline.platformtest.LocalService;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class ElementListenerIT extends RegistryTest {

  private static final Duration PATIENCE = Duration.ofSeconds(30);
  private static final String TOPIC = "inventory.resource-changed.v1";
  private static KafkaProducer<String, String> inventory;

  @Autowired private MeterRegistry metrics;

  @BeforeAll
  static void open() {
    LocalService.kafka().start();
    inventory = LocalService.kafka().producerOf("inventory");
  }

  @AfterAll
  static void close() {
    inventory.close();
  }

  @Test
  void elementOfTheInventoryCanGetASourceUntilItIsRemoved() throws Exception {
    UUID tenant = operator(false);
    Calls admin = admin(tenant);
    String profile = admin.made(Calls.PROFILES, profile("Core routers")).get("id").asString();
    UUID element = UUID.randomUUID();
    UUID port = UUID.randomUUID();

    send(tenant, port, resource(port, "PORT", "installed", 1));
    inventory
        .send(new ProducerRecord<>(TOPIC, tenant + ":" + element, null))
        .get(20, TimeUnit.SECONDS);
    send(tenant, element, resource(element, "MANAGED_ELEMENT", "installed", 1));

    await().atMost(PATIENCE).until(() -> sourceOf(admin, profile, element) == 201);
    assertThat(sourceOf(admin, profile, port)).isEqualTo(422);
    send(tenant, element, resource(element, "MANAGED_ELEMENT", "removed", 2));
    await().atMost(PATIENCE).until(() -> sourceOf(admin, profile, element) == 422);
    assertThat(metrics.counter("faultline.dlt", "topic", TOPIC, "group", "intake-sources").count())
        .isZero();
  }

  private static int sourceOf(Calls admin, String profile, UUID element) {
    return admin
        .post(
            Calls.SOURCES,
            with(inform("NR-" + UUID.randomUUID(), profile), Map.of("elementId", element)))
        .status();
  }

  private static Map<String, @Nullable Object> resource(
      UUID id, String kind, String lifecycle, int version) {
    Map<String, @Nullable Object> state = new HashMap<>();
    state.put("resourceId", id);
    state.put("kind", kind);
    state.put("name", "NR-AGG-03");
    state.put("lifecycle", lifecycle);
    state.put("management", version == 1 ? Map.of("address", "10.211.7.10", "port", 161) : null);
    state.put("version", version);
    state.put("addedLater", true);
    return state;
  }

  private static void send(UUID tenant, UUID id, Map<String, @Nullable Object> state)
      throws Exception {
    ProducerRecord<String, String> record =
        new ProducerRecord<>(TOPIC, tenant + ":" + id, Calls.JSON.writeValueAsString(state));
    Headers.write(
        record,
        Uuid7.at(Instant.now()),
        tenant,
        "resource-changed",
        Map.of(Headers.SCHEMA_VERSION, "1", Headers.OCCURRED_AT, "2027-01-16T09:00:00Z"));
    inventory.send(record).get(20, TimeUnit.SECONDS);
  }
}
