package dev.faultline.fault;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import dev.faultline.fault.application.SliceEvents;
import dev.faultline.fault.domain.SliceEvent;
import dev.faultline.platform.messaging.Headers;
import dev.faultline.platform.tenancy.TenantContext;
import dev.faultline.platformtest.LocalService;
import dev.faultline.platformtest.TestIdentity;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import java.util.stream.Stream;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureRestTestClient;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.web.servlet.client.RestTestClient;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.util.function.SingletonSupplier;
import org.testcontainers.containers.Container.ExecResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@AutoConfigureRestTestClient
@ContextConfiguration(initializers = FaultServices.class)
class SliceEventsIT {

  private static final String TOPIC = "intake.raw-event.v3";
  private static final Supplier<KafkaProducer<String, String>> INTAKE =
      SingletonSupplier.of(() -> LocalService.kafka().producerOf("intake"));
  private static final String EVENTS = "/api/fault/v1/slice-events";
  private static final UUID TENANT = UUID.fromString("11111111-1111-7111-8111-111111111111");
  private static final Duration LIMIT = Duration.ofSeconds(30);

  private final RestTestClient client;
  @Autowired private JdbcClient database;
  @Autowired private JsonMapper json;
  @Autowired private SliceEvents events;
  @Autowired private TransactionOperations transactions;

  @Autowired
  SliceEventsIT(RestTestClient client) {
    String token = TestIdentity.shared().staff(TENANT, "noc_operator");
    this.client = client.mutate().defaultHeaders(headers -> headers.setBearerAuth(token)).build();
  }

  @AfterEach
  void bringEverythingBack() {
    LocalService.POSTGRES.resume();
  }

  @Test
  void f00T02_recordBecomesOneRowWithItsMessageIdEvenWhenItComesTwice() throws Exception {
    UUID id = UUID.randomUUID();
    UUID last = UUID.randomUUID();
    String message = message(id, "hello");

    send(message);
    send(message);
    send(message(last, "after both"));

    await().atMost(LIMIT).until(() -> rowsWith(last) == 1);
    assertThat(rowsWith(id)).isEqualTo(1);
    assertThat(
            asTenant(
                TENANT,
                () ->
                    database
                        .sql("select body, tenant_id from slice_event where id = ?")
                        .param(id)
                        .query()
                        .singleRow()))
        .isEqualTo(Map.of("body", "hello", "tenant_id", TENANT));
  }

  @ParameterizedTest
  @ValueSource(strings = {"no json", "{}", "null", "{\"messageId\":\"not-an-id\"}"})
  void recordThatCannotBeReadDoesNotStopTheOnesBehindIt(String broken) throws Exception {
    UUID next = UUID.randomUUID();

    send(broken);
    send(message(next, "still here"));

    await().atMost(LIMIT).until(() -> rowsWith(next) == 1);
  }

  @Test
  void deletionMarkerDoesNotStopTheRecordsBehindIt() throws Exception {
    UUID next = UUID.randomUUID();

    send(null);
    send(message(next, "still here"));

    await().atMost(LIMIT).until(() -> rowsWith(next) == 1);
  }

  @ParameterizedTest
  @MethodSource("refusedByTheDatabase")
  void recordThatTheDatabaseRefusesDoesNotStopTheOnesBesideIt(String text, String receivedAt)
      throws Exception {
    UUID before = UUID.randomUUID();
    UUID refused = UUID.randomUUID();
    UUID after = UUID.randomUUID();

    send(message(before, "before"));
    send(message(refused, text).replace("2027-01-01T00:00:00Z", receivedAt));
    send(message(after, "after"));

    await().atMost(LIMIT).until(() -> rowsWith(before) == 1 && rowsWith(after) == 1);
    assertThat(rowsWith(refused)).isZero();
  }

  static Stream<Arguments> refusedByTheDatabase() {
    String usual = "2027-01-01T00:00:00Z";
    return Stream.of(
        Arguments.of("", usual),
        Arguments.of("x".repeat(8_193), usual),
        Arguments.of("nul \u0000 inside", usual),
        Arguments.of("too far away", "+999999-01-01T00:00:00Z"));
  }

  @Test
  void trapHasNoLineToShowAndIsPassedOver() throws Exception {
    UUID trap = UUID.randomUUID();
    UUID after = UUID.randomUUID();

    send(
        json.writeValueAsString(
            Map.of(
                "messageId",
                trap,
                "receivedAt",
                "2027-01-01T00:00:00Z",
                "channel",
                "SNMP_TRAP",
                "snmp",
                Map.of("trapOid", "1.3.6.1.6.3.1.1.5.3", "varbinds", List.of()))));
    send(message(after, "after the trap"));

    await().atMost(LIMIT).until(() -> rowsWith(after) == 1);
    assertThat(rowsWith(trap)).isZero();
  }

  @Test
  void recordsOfEachTenantStayApartAndAnUnknownTenantIsRefused() throws Exception {
    UUID both = UUID.randomUUID();
    UUID nobody = UUID.randomUUID();
    UUID unknown = UUID.randomUUID();
    UUID last = UUID.randomUUID();

    send(unknown, nobody.toString(), message(nobody, "of nobody"));
    send(TestIdentity.OSTREL, both.toString(), message(both, "of ostrel"));
    send(message(both, "of veldmark"));
    send(message(last, "after them"));

    await()
        .atMost(LIMIT)
        .until(() -> rowsWith(last) == 1 && rowsOf(TestIdentity.OSTREL, both) == 1);
    assertThat(rowsWith(both)).isEqualTo(1);
    assertThat(rowsWith(nobody)).isZero();
    assertThat(rowsOf(TestIdentity.OSTREL, nobody)).isZero();
    assertThat(rowsOf(unknown, nobody)).isZero();
  }

  @Test
  void eventsWaitWhileTheDatabaseIsAwayAndThePageSaysSo() throws Exception {
    UUID id = UUID.randomUUID();
    LocalService.POSTGRES.pause();
    send(message(id, "sent during the outage"));

    client
        .get()
        .uri(EVENTS)
        .exchange()
        .expectStatus()
        .isEqualTo(503)
        .expectHeader()
        .contentType(MediaType.APPLICATION_PROBLEM_JSON)
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("database-unavailable");
    client.get().uri("/actuator/health/readiness").exchange().expectStatus().isEqualTo(503);
    client.get().uri("/actuator/health/liveness").exchange().expectStatus().isOk();

    LocalService.POSTGRES.resume();

    await().atMost(LIMIT).ignoreExceptions().until(() -> rowsWith(id) == 1);
  }

  @Test
  void newestComesFirstAndTheLimitHolds() {
    Instant later = Instant.parse("2099-01-01T00:00:00Z");
    SliceEvent older = new SliceEvent(UUID.randomUUID(), TENANT, later, "older");
    SliceEvent newer = new SliceEvent(UUID.randomUUID(), TENANT, later.plusSeconds(1), "newer");
    TenantContext.run(TENANT, () -> events.add(List.of(older, newer)));

    client
        .get()
        .uri(EVENTS + "?limit=2")
        .exchange()
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.items.length()")
        .isEqualTo(2)
        .jsonPath("$.items[0].id")
        .isEqualTo(newer.id().toString())
        .jsonPath("$.items[0].receivedAt")
        .isEqualTo("2099-01-01T00:00:01Z")
        .jsonPath("$.items[1].body")
        .isEqualTo("older")
        .jsonPath("$.nextCursor")
        .isEmpty();
  }

  @Test
  void f02T08_anotherOperatorSeesNoneOfTheLines() {
    SliceEvent own =
        new SliceEvent(UUID.randomUUID(), TENANT, Instant.parse("2099-01-02T00:00:00Z"), "own");
    TenantContext.run(TENANT, () -> events.add(List.of(own)));
    UUID another = UUID.randomUUID();
    database
        .sql(
            """
            insert into tenant_ref (tenant_id, slug, name, zone, status)
            values (?, 'no-lines-yet', 'No lines yet', 'Europe/Lisbon', 'ACTIVE')
            """)
        .param(another)
        .update();

    client
        .get()
        .uri(EVENTS)
        .exchange()
        .expectBody(String.class)
        .value(page -> assertThat(page).contains(own.id().toString()));
    client
        .get()
        .uri(EVENTS)
        .headers(
            headers -> headers.setBearerAuth(TestIdentity.shared().staff(another, "noc_operator")))
        .exchange()
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.items.length()")
        .isEqualTo(0);
  }

  @ParameterizedTest
  @ValueSource(strings = {"0", "201", "100000", "many"})
  void limitOutsideItsBoundsIsRefused(String limit) {
    client
        .get()
        .uri(EVENTS + "?limit=" + limit)
        .exchange()
        .expectStatus()
        .isBadRequest()
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("validation")
        .jsonPath("$.type")
        .isEqualTo("https://faultline.dev/problems/validation");
  }

  @Test
  void loginOfTheServiceCanNeitherChangeNorDeleteAndOwnsNothing() {
    assertThat(
            database
                .sql(
                    """
                    select has_table_privilege('slice_event', 'update')
                        or has_table_privilege('slice_event', 'delete')
                        or has_table_privilege('slice_event', 'truncate')
                        or pg_has_role((select relowner from pg_class where relname = 'slice_event'), 'member')
                    """)
                .query(Boolean.class)
                .single())
        .isFalse();
  }

  @Test
  void initScriptCanRunAgain() throws Exception {
    ExecResult second =
        LocalService.POSTGRES
            .container()
            .execInContainer("bash", "/docker-entrypoint-initdb.d/init.sh");

    assertThat(second.getExitCode()).as(second.getStderr()).isZero();
  }

  private void send(String message) throws Exception {
    JsonNode id = isAnObject(message) ? json.readTree(message).get("messageId") : null;
    send(TENANT, id == null ? UUID.randomUUID().toString() : id.asString(), message);
  }

  private static boolean isAnObject(String message) {
    return message != null && message.startsWith("{");
  }

  private void send(UUID tenant, String id, String message) throws Exception {
    ProducerRecord<String, String> stored = new ProducerRecord<>(TOPIC, tenant + ":dev", message);
    Map.of(
            Headers.MESSAGE_ID, id,
            Headers.TENANT_ID, tenant.toString(),
            Headers.TYPE, "raw-event",
            Headers.SCHEMA_VERSION, "3",
            Headers.OCCURRED_AT, "2027-01-01T00:00:00Z")
        .forEach((name, value) -> stored.headers().add(name, value.getBytes(UTF_8)));
    INTAKE.get().send(stored).get(20, TimeUnit.SECONDS);
  }

  private String message(UUID id, String text) {
    return json.writeValueAsString(
        Map.of(
            "messageId",
            id,
            "tenantId",
            TENANT,
            "receivedAt",
            "2027-01-01T00:00:00Z",
            "channel",
            "SYSLOG_UDP",
            "syslog",
            Map.of("text", text),
            "truncated",
            false));
  }

  private int rowsWith(UUID id) {
    return rowsOf(TENANT, id);
  }

  private int rowsOf(UUID tenant, UUID id) {
    return asTenant(
        tenant,
        () ->
            database
                .sql("select count(*) from slice_event where id = ?")
                .param(id)
                .query(Integer.class)
                .single());
  }

  private <T> T asTenant(UUID tenant, Supplier<T> work) {
    return TenantContext.call(tenant, () -> transactions.execute(begun -> work.get()));
  }
}
