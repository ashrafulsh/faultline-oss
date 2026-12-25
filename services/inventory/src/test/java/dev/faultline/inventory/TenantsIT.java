package dev.faultline.inventory;

import static dev.faultline.platformtest.TestIdentity.VELDMARK;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import dev.faultline.inventory.Calls.Answer;
import dev.faultline.inventory.application.Tenants;
import dev.faultline.inventory.domain.NewTenant;
import dev.faultline.inventory.domain.Tenant.Status;
import dev.faultline.platform.tenancy.Tenant;
import dev.faultline.platform.tenancy.TenantContext;
import dev.faultline.platformtest.LocalService;
import dev.faultline.platformtest.RoundTrips;
import dev.faultline.platformtest.TestIdentity;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.IntStream;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureRestTestClient;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.web.servlet.client.RestTestClient;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;

@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@AutoConfigureRestTestClient
@ContextConfiguration(initializers = InventoryServices.class)
@Import(RoundTrips.class)
class TenantsIT {

  private static final TopicPartition TOPIC = new TopicPartition("inventory.tenant-changed.v1", 0);
  private static final Duration PATIENCE = Duration.ofSeconds(30);

  private final RestTestClient client;
  private final Calls platform;

  @Autowired private JdbcClient database;
  @Autowired private TransactionTemplate transaction;
  @Autowired private Tenants tenants;
  @Autowired private RoundTrips trips;

  @Autowired
  TenantsIT(RestTestClient client) {
    this.client = client;
    platform = new Calls(client, TestIdentity.shared().withoutTenant("platform_admin"));
  }

  @AfterEach
  void bringEverythingBack() {
    LocalService.KAFKA.resume();
  }

  @Test
  void f03T14_newTenantIsAnnouncedAndItsPeopleMayComeIn() {
    String slug = fresh();

    Answer made = platform.create(slug);

    assertThat(made.status()).as(made.body().toString()).isEqualTo(201);
    assertThat(made.tag()).isEqualTo("\"1\"");
    assertThat(made.body().get("status").asString()).isEqualTo("ACTIVE");
    String id = made.body().get("id").asString();
    Calls member = member(id);
    await().atMost(PATIENCE).until(() -> member.get("/api/inventory/v1/tenant").status() == 200);
    assertThat(member.get("/api/inventory/v1/tenant").body()).isEqualTo(made.body());
    ConsumerRecord<String, String> record = records(id).getFirst();
    assertThat(record.key()).isEqualTo(id);
    JsonNode state = Calls.JSON.readTree(record.value());
    assertThat(state.propertyNames())
        .containsExactlyInAnyOrder(
            "tenantId", "slug", "name", "zone", "status", "settings", "version");
    assertThat(state.get("tenantId").asString()).isEqualTo(id);
    assertThat(state.get("slug").asString()).isEqualTo(slug);
    assertThat(state.get("version").asInt()).isEqualTo(1);
    assertThat(state.get("settings").isEmpty()).isTrue();
  }

  @Test
  void changesOfAnOperatorAreEntriesOfThePlatform() {
    String slug = fresh();
    String id = platform.create(slug).body().get("id").asString();
    platform.status(id, "\"1\"", "SUSPENDED");
    platform.status(id, "\"1\"", "ACTIVE");

    JsonNode entries =
        platform.get("/api/inventory/v1/audit-events?objectId=" + id).body().get("items");
    assertThat(entries.findValuesAsString("action"))
        .containsExactly("tenant.status-changed", "tenant.created");
    JsonNode suspended = entries.get(0);
    assertThat(suspended.get("before").get("status").asString()).isEqualTo("ACTIVE");
    assertThat(suspended.get("after").get("status").asString()).isEqualTo("SUSPENDED");
    assertThat(suspended.get("after").get("slug").asString()).isEqualTo(slug);
    assertThat(suspended.get("actorName").asString()).isEqualTo("test.person");
    assertThat(suspended.get("actorAddress").asString()).isEqualTo("127.0.0.1");
    assertThat(entries.get(1).get("before").isNull()).isTrue();
  }

  @Test
  void suspendedTenantIsLockedOutUntilItIsActiveAgain() {
    String id = platform.create(fresh()).body().get("id").asString();
    Calls member = member(id);
    await().atMost(PATIENCE).until(() -> member.get("/api/inventory/v1/tenant").status() == 200);

    Answer suspended = platform.status(id, "\"1\"", "SUSPENDED");

    assertThat(suspended.status()).isEqualTo(200);
    assertThat(suspended.tag()).isEqualTo("\"2\"");
    await()
        .atMost(PATIENCE)
        .until(() -> member.get("/api/inventory/v1/tenant").code().equals("tenant-suspended"));
    assertThat(platform.status(id, suspended.tag(), "ACTIVE").body().get("version").asInt())
        .isEqualTo(3);
    await().atMost(PATIENCE).until(() -> member.get("/api/inventory/v1/tenant").status() == 200);
  }

  @Test
  void suspensionHoldsHereAtOnceAlsoWithoutKafka() {
    String id = platform.create(fresh()).body().get("id").asString();
    Calls member = member(id);
    LocalService.KAFKA.pause();

    assertThat(member.get("/api/inventory/v1/tenant").status()).isEqualTo(200);
    platform.status(id, "\"1\"", "SUSPENDED");

    assertThat(member.get("/api/inventory/v1/tenant").code()).isEqualTo("tenant-suspended");
  }

  @Test
  void theSameStatusSendsTheStateAgain() {
    String id = platform.create(fresh()).body().get("id").asString();

    platform.status(id, "\"1\"", "ACTIVE");

    await().atMost(PATIENCE).until(() -> records(id).size() == 2);
    assertThat(records(id))
        .extracting(record -> Calls.JSON.readTree(record.value()).get("version").asInt())
        .containsExactly(1, 2);
  }

  @Test
  void f03T08_changeOfAnOldStateIsRefusedAndChangesNothing() {
    String id = platform.create(fresh()).body().get("id").asString();
    platform.status(id, "\"1\"", "SUSPENDED");

    assertThat(platform.status(id, "\"1\"", "ACTIVE").code()).isEqualTo("changed-meanwhile");
    assertThat(platform.status(id, "\"1\"", "ACTIVE").status()).isEqualTo(412);
    assertThat(platform.status(id, null, "ACTIVE").status()).isEqualTo(428);
    Answer nobody = platform.status(UUID.randomUUID().toString(), "\"1\"", "ACTIVE");
    assertThat(nobody.status()).isEqualTo(404);
    assertThat(nobody.code()).isEqualTo("tenant-not-found");
    assertThat(platform.status(id, "\"2\"", "CLOSED").status()).isEqualTo(400);
    assertThat(tenants.get(UUID.fromString(id)).status()).isEqualTo(Status.SUSPENDED);
  }

  @Test
  void shortNameIsUsedOnce() {
    String slug = fresh();
    platform.create(slug);

    Answer second = platform.create(slug);

    assertThat(second.status()).isEqualTo(409);
    assertThat(second.code()).isEqualTo("slug-taken");
  }

  @Test
  void f03T07_twentyPostsWithOneKeyMakeOneTenant() throws Exception {
    String key = UUID.randomUUID().toString();
    Map<String, Object> wanted = Map.of("slug", fresh(), "name", "Twenty", "zone", "UTC");
    List<Answer> answers = new ArrayList<>();
    try (ExecutorService callers = Executors.newFixedThreadPool(20)) {
      List<Future<Answer>> calls =
          IntStream.range(0, 20)
              .mapToObj(number -> callers.submit(() -> platform.create(key, wanted)))
              .toList();
      for (Future<Answer> call : calls) {
        answers.add(call.get());
      }
    }

    assertThat(answers)
        .allSatisfy(
            answer ->
                assertThat(answer.status() + " " + answer.code()).isIn("201 ", "409 in-progress"));
    assertThat(answers)
        .filteredOn(answer -> answer.status() == 201)
        .extracting(answer -> answer.body().get("id").asString())
        .isNotEmpty()
        .containsOnly(platform.create(key, wanted).body().get("id").asString());
    Map<String, Object> other = new HashMap<>(wanted);
    other.put("name", "Twenty one");
    assertThat(platform.create(key, other).code()).isEqualTo("idempotency-mismatch");
  }

  @Test
  void wrongFieldsAreNamedOneByOne() {
    Answer refused =
        platform.create(
            UUID.randomUUID().toString(), Map.of("slug", "X", "name", "?", "zone", "Mars/Olympus"));

    assertThat(refused.status()).isEqualTo(400);
    assertThat(refused.code()).isEqualTo("validation");
    assertThat(refused.body().get("errors").findValuesAsString("pointer"))
        .containsExactly("/slug", "/name", "/zone");
  }

  @Test
  void pagesFollowEachOtherWithoutGapOrRepetition() {
    IntStream.range(0, 5).forEach(number -> platform.create(fresh()));

    List<String> read = readInPagesOf(2);
    assertThat(read).isSorted().doesNotHaveDuplicates().contains("veldmark", "ostrel");
    assertThat(read).isEqualTo(readInPagesOf(200));
  }

  private List<String> readInPagesOf(int limit) {
    List<String> read = new ArrayList<>();
    String cursor = "";
    do {
      JsonNode page = platform.get(Calls.TENANTS + "?limit=" + limit + cursor).body();
      read.addAll(page.get("items").findValuesAsString("slug"));
      cursor =
          page.get("nextCursor").isNull() ? null : "&cursor=" + page.get("nextCursor").asString();
    } while (cursor != null);
    return read;
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "limit=0",
        "limit=201",
        "limit=x",
        "cursor=%25",
        "cursor=QUJD",
        "cursor=",
        "cursor=ZGVtbw=="
      })
  void parametersOutsideTheirLimitsAreRefused(String query) {
    assertThat(platform.get(Calls.TENANTS + "?" + query).status()).isEqualTo(400);
  }

  @Test
  void f03_oneAndFiftyTenantsNeedTheSameRoundTrips() {
    TenantContext.run(
        Tenant.PLATFORM,
        () ->
            IntStream.range(0, 50)
                .forEach(number -> tenants.create(NewTenant.of(fresh(), "Many", "UTC"))));

    List<String> one = trips.during(() -> tenants.after("", 1));
    List<String> many = trips.during(() -> assertThat(tenants.after("", 50)).hasSize(50));

    assertThat(many).isEqualTo(one).hasSize(1);
  }

  @Test
  void zonesComeFromTheServer() {
    assertThat(
            platform
                .get("/api/inventory/v1/zones")
                .body()
                .get("items")
                .valueStream()
                .map(JsonNode::asString))
        .contains("Europe/Copenhagen", "UTC")
        .doesNotContain("SystemV/EST5");
  }

  @Test
  void configuredTenantsAreKeptOnceAndNeverChangedAgain() {
    int version = tenants.get(VELDMARK).version();

    tenants.keep(VELDMARK, NewTenant.of("veldmark", "Another name", "UTC"), Status.SUSPENDED);

    assertThat(tenants.get(VELDMARK).name()).isEqualTo("Veldmark Telecom");
    assertThat(tenants.get(VELDMARK).status()).isEqualTo(Status.ACTIVE);
    assertThat(tenants.get(VELDMARK).version()).isEqualTo(version);
    await().atMost(PATIENCE).until(() -> !records(VELDMARK.toString()).isEmpty());
  }

  @Test
  void f03_twoHundredTenantsMadeWithoutKafkaArriveInTheirOrder() {
    LocalService.KAFKA.pause();
    List<String> made =
        TenantContext.call(
            Tenant.PLATFORM,
            () ->
                IntStream.range(0, 200)
                    .mapToObj(
                        number -> tenants.create(NewTenant.of(fresh(), "Waiting " + number, "UTC")))
                    .map(tenant -> tenant.id().toString())
                    .toList());
    LocalService.KAFKA.resume();

    await()
        .atMost(Duration.ofSeconds(60))
        .until(() -> records().stream().map(ConsumerRecord::key).toList().containsAll(made));

    assertThat(records().stream().map(ConsumerRecord::key).filter(made::contains).distinct())
        .containsExactlyElementsOf(made);
  }

  @Test
  void nobodyMayDeleteATenant() {
    Boolean allowed =
        database
            .sql("select has_table_privilege('tenant', 'delete, truncate')")
            .query(Boolean.class)
            .single();
    assertThat(allowed).isFalse();
  }

  @Test
  void theEventStandsUnderItsTenant() {
    UUID id = UUID.fromString(platform.create(fresh()).body().get("id").asString());

    Integer events =
        TenantContext.call(
            id,
            () ->
                transaction.execute(
                    begun ->
                        database
                            .sql("select count(*) from outbox_event")
                            .query(Integer.class)
                            .single()));

    assertThat(events).isOne();
  }

  private Calls member(String tenant) {
    return new Calls(client, TestIdentity.shared().staff(UUID.fromString(tenant), "noc_operator"));
  }

  private static String fresh() {
    return "t-" + UUID.randomUUID().toString().substring(0, 18);
  }

  private static List<ConsumerRecord<String, String>> records(String key) {
    return records().stream().filter(record -> key.equals(record.key())).toList();
  }

  private static List<ConsumerRecord<String, String>> records() {
    Map<String, Object> login = new HashMap<>(LocalService.kafka().loginOf("admin"));
    login.put("isolation.level", "read_committed");
    try (KafkaConsumer<String, String> reader =
        new KafkaConsumer<>(login, new StringDeserializer(), new StringDeserializer())) {
      reader.assign(List.of(TOPIC));
      reader.seekToBeginning(List.of(TOPIC));
      long end = reader.endOffsets(List.of(TOPIC)).get(TOPIC);
      List<ConsumerRecord<String, String>> found = new ArrayList<>();
      while (reader.position(TOPIC) < end) {
        found.addAll(reader.poll(Duration.ofSeconds(1)).records(TOPIC));
      }
      return found;
    }
  }
}
