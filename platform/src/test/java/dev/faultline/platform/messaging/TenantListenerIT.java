package dev.faultline.platform.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import dev.faultline.platform.Uuid7;
import dev.faultline.platform.tenancy.Tenant;
import dev.faultline.platform.tenancy.TenantDirectory;
import dev.faultline.platformtest.LocalService;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.json.JsonMapper;

class TenantListenerIT extends MessagingTest {

  private static final String TOPIC = "inventory.tenant-changed.v1";
  private static final String GROUP = "fault-tenants";
  private static KafkaProducer<String, String> inventory;

  @Autowired private TenantDirectory tenants;
  @Autowired private MeterRegistry metrics;

  private final UUID tenant = UUID.randomUUID();
  private final String slug = "t-" + tenant.toString().substring(0, 13);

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
  void f03T14_recordOfATenantThatNobodyKnowsMakesIt() throws Exception {
    send(tenant, payload(tenant, "ACTIVE", 1));

    awaitVersion(1);

    assertThat(tenants.find(tenant))
        .contains(
            new Tenant(tenant, slug, "Demo Three", "Europe/Copenhagen", Tenant.Status.ACTIVE));
    assertThat(
            database
                .sql("select settings ->> 'autoTicketAfterSeconds' from tenant_ref where slug = ?")
                .param(slug)
                .query(String.class)
                .single())
        .isEqualTo("90");
  }

  @Test
  void theNewestVersionStaysWhateverComesLater() throws Exception {
    send(tenant, payload(tenant, "ACTIVE", 1));
    send(tenant, payload(tenant, "SUSPENDED", 3));
    send(tenant, payload(tenant, "ACTIVE", 2));
    UUID last = UUID.randomUUID();
    send(last, payload(last, "ACTIVE", 1));

    await().atMost(PATIENCE).until(() -> tenants.find(last).isPresent());

    assertThat(tenants.find(tenant))
        .get()
        .extracting(Tenant::status)
        .isEqualTo(Tenant.Status.SUSPENDED);
    assertThat(version()).isEqualTo(3);
  }

  static Stream<Arguments> unfit() {
    return Stream.of(
        Arguments.of("tenantId", UUID.randomUUID().toString()),
        Arguments.of("tenantId", null),
        Arguments.of("slug", null),
        Arguments.of("slug", "Not A Slug"),
        Arguments.of("status", null),
        Arguments.of("status", "CLOSED"),
        Arguments.of("settings", null),
        Arguments.of("version", null));
  }

  @ParameterizedTest
  @MethodSource("unfit")
  void recordThatSaysTooLittleOrSomethingElseIsSetAside(String field, @Nullable Object value)
      throws Exception {
    double before = letters();
    Map<String, Object> payload = payload(tenant, "ACTIVE", 1);
    payload.put(field, value);

    send(tenant, payload);

    await().atMost(PATIENCE).until(() -> letters() == before + 1);
    assertThat(tenants.find(tenant)).isEmpty();
  }

  @Test
  void f03T14_thePlatformIsNoTenant() throws Exception {
    double before = letters();

    send(Tenant.PLATFORM, payload(Tenant.PLATFORM, "ACTIVE", 1));

    await().atMost(PATIENCE).until(() -> letters() == before + 1);
    assertThat(tenants.find(Tenant.PLATFORM)).isEmpty();
  }

  private Map<String, Object> payload(UUID id, String status, int version) {
    return new HashMap<>(
        Map.of(
            "tenantId",
            id,
            "slug",
            "t-" + id.toString().substring(0, 13),
            "name",
            "Demo Three",
            "zone",
            "Europe/Copenhagen",
            "status",
            status,
            "settings",
            Map.of("autoTicketAfterSeconds", 90),
            "version",
            version,
            "addedLater",
            List.of(1)));
  }

  private static void send(UUID tenant, Map<String, Object> payload) throws Exception {
    ProducerRecord<String, String> record =
        new ProducerRecord<>(
            TOPIC, tenant.toString(), JsonMapper.shared().writeValueAsString(payload));
    Headers.write(
        record,
        Uuid7.at(Instant.now()),
        tenant,
        "tenant-changed",
        Map.of(Headers.SCHEMA_VERSION, "1", Headers.OCCURRED_AT, "2027-01-16T09:00:00Z"));
    inventory.send(record).get(20, TimeUnit.SECONDS);
  }

  private void awaitVersion(int version) {
    await().atMost(PATIENCE).until(() -> tenants.find(tenant).isPresent() && version() == version);
  }

  private int version() {
    return database
        .sql("select version from tenant_ref where tenant_id = ?")
        .param(tenant)
        .query(Integer.class)
        .single();
  }

  private double letters() {
    return metrics.counter("faultline.dlt", "topic", TOPIC, "group", GROUP).count();
  }
}
