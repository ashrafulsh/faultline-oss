package dev.faultline.inventory;

import static dev.faultline.inventory.Calls.RELATIONS;
import static dev.faultline.inventory.Calls.RESOURCES;
import static dev.faultline.inventory.Calls.SERVICES;
import static dev.faultline.platformtest.TestIdentity.OSTREL;
import static dev.faultline.platformtest.TestIdentity.VELDMARK;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import dev.faultline.inventory.Calls.Answer;
import dev.faultline.platform.tenancy.TenantContext;
import dev.faultline.platformtest.PinnedImages;
import dev.faultline.platformtest.TestIdentity;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureRestTestClient;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.web.servlet.client.RestTestClient;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;

@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@AutoConfigureRestTestClient
@ContextConfiguration(initializers = InventoryServices.class)
class ServicesIT {

  private static final Duration PATIENCE = Duration.ofSeconds(30);
  private static final String SERVICE_CHANGED = "inventory.service-changed.v1";

  private final Calls engineer;
  private final Calls operator;
  private final Calls stranger;

  @Autowired private JdbcClient database;
  @Autowired private TransactionTemplate transaction;

  @Autowired
  ServicesIT(RestTestClient client) {
    TestIdentity people = TestIdentity.shared();
    engineer = new Calls(client, people.staff(VELDMARK, "network_engineer"));
    operator = new Calls(client, people.staff(VELDMARK, "noc_operator"));
    stranger = new Calls(client, people.staff(OSTREL, "network_engineer"));
  }

  @Test
  void newServiceIsReadAnnouncedAndCanBeChanged() {
    Map<String, Object> wanted = plan("Emergency calls");
    wanted.put("customerRef", "Lindqvist Bakery Group");

    Answer made = engineer.post(SERVICES, wanted);

    assertThat(made.status()).as(made.body().toString()).isEqualTo(201);
    assertThat(made.tag()).isEqualTo("\"1\"");
    assertThat(made.body().get("state").asString()).isEqualTo("designed");
    assertThat(operator.get(path(made.body())).body()).isEqualTo(made.body());
    Map<String, Object> change = new HashMap<>(Map.of("state", "active"));
    change.put("customerRef", null);
    Answer changed = engineer.patch(path(made.body()), "\"1\"", change);
    assertThat(changed.tag()).isEqualTo("\"2\"");
    assertThat(changed.body().get("customerRef").isNull()).isTrue();
    assertThat(changed.body().get("name")).isEqualTo(made.body().get("name"));
    assertThat(engineer.patch(path(made.body()), "\"1\"", change).status()).isEqualTo(412);
    assertThat(engineer.patch(path(made.body()), "\"2\"", change).tag()).isEqualTo("\"2\"");
    assertThat(engineer.patch(path(made.body()), "\"2\"", Map.of("state", "designed")).code())
        .isEqualTo("state-step");
    List<ConsumerRecord<String, String>> records = records(made.body(), 2);
    assertThat(records).hasSize(2);
    JsonNode state = Calls.JSON.readTree(records.getLast().value());
    assertThat(state.propertyNames())
        .containsExactlyInAnyOrderElementsOf(schema().get("properties").propertyNames());
    assertThat(state.get("criticality").asString()).isEqualTo("emergency");
    assertThat(state.get("version").asInt()).isEqualTo(2);
  }

  @Test
  void wrongFieldsAndTakenCodesAreRefused() {
    Map<String, Object> wanted = plan("One");
    JsonNode made = service(wanted);

    assertThat(engineer.post(SERVICES, wanted).code()).isEqualTo("code-taken");
    JsonNode other = service(plan("Two"));
    assertThat(engineer.patch(path(other), "\"1\"", Map.of("code", text(made, "code"))).code())
        .isEqualTo("code-taken");
    Answer empty = engineer.post(SERVICES, Map.of());
    assertThat(empty.status()).isEqualTo(422);
    assertThat(empty.body().get("errors")).hasSize(4);
    wanted.put("state", "suspended");
    wanted.put("code", code());
    assertThat(engineer.post(SERVICES, wanted).status()).isEqualTo(422);
    assertThat(engineer.post(SERVICES, List.of()).status()).isEqualTo(400);
    assertThat(operator.post(SERVICES, plan("Three")).status()).isEqualTo(403);
  }

  @Test
  void listIsFilteredAndGoesOnWhereItStopped() {
    String mark = code();
    IntStream.range(0, 5)
        .forEach(
            number -> {
              Map<String, Object> wanted = plan(mark + "/" + number + "=x");
              wanted.put("criticality", number == 0 ? "high" : "normal");
              service(wanted);
            });

    JsonNode first = operator.get(SERVICES + "?limit=3&search=" + mark).body();
    JsonNode second =
        operator
            .get(SERVICES + "?limit=3&search=" + mark + "&cursor=" + text(first, "nextCursor"))
            .body();

    assertThat(names(first)).containsExactly(mark + "/0=x", mark + "/1=x", mark + "/2=x");
    assertThat(names(second)).containsExactly(mark + "/3=x", mark + "/4=x");
    assertThat(second.get("nextCursor").isNull()).isTrue();
    assertThat(names(operator.get(SERVICES + "?criticality=high&search=" + mark).body()))
        .containsExactly(mark + "/0=x");
    String code = text(first.get("items").get(1), "code");
    assertThat(names(operator.get(SERVICES + "?kind=CUSTOMER&search=" + code).body()))
        .containsExactly(mark + "/1=x");
    assertThat(names(operator.get(SERVICES + "?state=active&search=" + mark).body())).isEmpty();
    assertThat(names(stranger.get(SERVICES + "?search=" + mark).body())).isEmpty();
    assertThat(
            Stream.of("state=gone", "state=", "criticality=", "kind=", "kind=customer")
                .map(filter -> operator.get(SERVICES + "?" + filter).status()))
        .containsOnly(400);
  }

  @Test
  void groupsOfAServiceAreReplacedAndKeepTheirIds() {
    List<JsonNode> radios = radios(3);
    JsonNode service = service(plan("Emergency"));
    String path = path(service) + "/dependencies";

    Answer set = engineer.put(path, "\"1\"", needs(group("radio", 2, radios)));

    assertThat(set.status()).as(set.body().toString()).isEqualTo(200);
    assertThat(set.tag()).isEqualTo("\"2\"");
    JsonNode group = set.body().get("groups").get(0);
    assertThat(group.get("minUp").asInt()).isEqualTo(2);
    assertThat(names(group.get("providers")))
        .containsExactlyInAnyOrderElementsOf(
            radios.stream().map(one -> text(one, "name")).toList());
    assertThat(operator.get(path).body()).isEqualTo(set.body());
    assertThat(engineer.put(path, "\"2\"", needs(group("radio", 2, radios))).tag())
        .isEqualTo("\"2\"");
    assertThat(engineer.put(path, "\"1\"", needs()).status()).isEqualTo(412);
    Answer again =
        engineer.put(
            path,
            "\"2\"",
            needs(group("radio", 1, radios.subList(0, 2)), group("last", 1, radios.subList(2, 3))));
    assertThat(again.tag()).isEqualTo("\"3\"");
    assertThat(again.body().get("groups").valueStream().map(one -> text(one, "id")))
        .contains(text(group, "id"));
    JsonNode state = Calls.JSON.readTree(records(service, 3).getLast().value());
    assertThat(state.get("groups")).hasSize(2);
    assertThat(engineer.put(path, "\"3\"", needs()).body().get("groups")).isEmpty();
  }

  @Test
  void groupsOfAResourceTravelAsRelationsAndStandInItsHistory() {
    List<JsonNode> parts = radios(3);
    JsonNode radio = parts.get(0);
    String path = RESOURCES + "/" + text(radio, "id") + "/dependencies";
    Instant before = Instant.now();

    Answer set = engineer.put(path, "\"1\"", needs(group("uplink", 1, parts.subList(1, 3))));

    assertThat(set.status()).as(set.body().toString()).isEqualTo(200);
    assertThat(set.tag()).isEqualTo("\"2\"");
    assertThat(operator.get(path).body()).isEqualTo(set.body());
    String relations = RESOURCES + "/" + text(radio, "id") + "/relations";
    JsonNode relation = operator.get(relations).body().get("items").get(0).get("relation");
    ConsumerRecord<String, String> record = relationRecords(relation, 1).getFirst();
    JsonNode attrs = Calls.JSON.readTree(record.value()).get("attrs");
    assertThat(attrs.get("minUp").asInt()).isEqualTo(1);
    assertThat(attrs.get("groupId")).isEqualTo(set.body().get("groups").get(0).get("id"));
    assertThat(engineer.put(path, "\"2\"", needs(group("uplink", 2, parts.subList(1, 3)))).tag())
        .isEqualTo("\"3\"");
    assertThat(operator.get(relations).body().get("items")).hasSize(2);
    assertThat(
            engineer
                .put(path, "\"3\"", needs(group("uplink", 1, parts.subList(1, 2))))
                .body()
                .get("groups")
                .get(0)
                .get("providers"))
        .hasSize(1);
    assertThat(operator.get(relations + "?asOf=" + before).body().get("items")).isEmpty();
    assertThat(engineer.delete(RELATIONS + "/" + text(relation, "id"), "\"1\"").status())
        .isEqualTo(404);
    JsonNode last = operator.get(relations).body().get("items").get(0).get("relation");
    assertThat(engineer.delete(RELATIONS + "/" + text(last, "id"), "\"1\"").code())
        .isEqualTo("use-dependencies");
    Map<String, Object> direct =
        Map.of(
            "type", "DEPENDS_ON",
            "fromId", text(parts.get(1), "id"),
            "toId", text(parts.get(2), "id"));
    assertThat(engineer.post(RELATIONS, direct).code()).isEqualTo("use-dependencies");
  }

  @Test
  void wrongGroupsAreRefused() {
    List<JsonNode> radios = radios(7);
    JsonNode service = service(plan("Emergency"));
    String path = path(service) + "/dependencies";
    JsonNode theirs = stranger.made(Map.of("kind", "FIBRE", "name", code()));

    Answer tooMany = engineer.put(path, "\"1\"", needs(group("radio", 8, radios)));
    Answer foreign = engineer.put(path, "\"1\"", needs(group("radio", 1, List.of(theirs))));

    assertThat(tooMany.status()).isEqualTo(422);
    assertThat(tooMany.body().get("errors").get(0).get("pointer").asString())
        .isEqualTo("/groups/0/minUp");
    assertThat(engineer.put(path, "\"1\"", needs(group("radio", 0, radios))).status())
        .isEqualTo(422);
    assertThat(foreign.code()).isEqualTo("unknown-provider");
    JsonNode place = engineer.made(Map.of("kind", "REGION", "name", code()));
    assertThat(engineer.put(path, "\"1\"", needs(group("place", 1, List.of(place)))).code())
        .isEqualTo("unknown-provider");
    assertThat(
            engineer
                .put(
                    "/api/inventory/v1/resources/" + text(place, "id") + "/dependencies",
                    "\"1\"",
                    needs(group("radio", 1, radios)))
                .code())
        .isEqualTo("place-needs-nothing");
    assertThat(engineer.put(path, "\"1\"", Map.of()).status()).isEqualTo(400);
    assertThat(stranger.put(path, "\"1\"", needs()).status()).isEqualTo(404);
    assertThat(stranger.get(path).status()).isEqualTo(404);
    assertThat(operator.put(path, "\"1\"", needs()).status()).isEqualTo(403);
    assertThat(operator.get(path).body().get("groups")).isEmpty();
  }

  @Test
  void servicesNeverNeedEachOtherInARing() {
    JsonNode first = service(plan("First"));
    JsonNode second = service(plan("Second"));
    JsonNode third = service(plan("Third"));
    needsService(first, second);
    needsService(second, third);

    Answer ring = engineer.put(path(third) + "/dependencies", "\"1\"", needs(serviceGroup(first)));

    assertThat(ring.status()).isEqualTo(422);
    assertThat(ring.code()).isEqualTo("service-cycle");
  }

  @Test
  void whatAServiceNeedsStaysAndNamesTheService() {
    List<JsonNode> radios = radios(2);
    JsonNode service = service(plan("Bakery line"));
    JsonNode upper = service(plan("Upper"));
    engineer.put(path(service) + "/dependencies", "\"1\"", needs(group("one", 1, radios)));
    needsService(upper, service);

    Answer resource = engineer.delete(RESOURCES + "/" + text(radios.get(0), "id"), "\"1\"");
    Answer needed = engineer.delete(path(service), "\"2\"");

    assertThat(resource.status()).isEqualTo(409);
    assertThat(names(resource.body().get("users"))).containsExactly("Bakery line");
    assertThat(needed.status()).isEqualTo(409);
    assertThat(names(needed.body().get("users"))).containsExactly("Upper");
    engineer.patch(path(upper), "\"2\"", Map.of("state", "active"));
    assertThat(engineer.delete(path(upper), "\"3\"").code()).isEqualTo("state-step");
    engineer.patch(path(upper), "\"3\"", Map.of("state", "terminated"));
    assertThat(engineer.put(path(upper) + "/dependencies", "\"4\"", needs()).code())
        .isEqualTo("service-terminated");
    assertThat(engineer.delete(path(upper), "\"4\"").status()).isEqualTo(204);
    assertThat(engineer.delete(path(service), "\"2\"").status()).isEqualTo(204);
    assertThat(engineer.delete(RESOURCES + "/" + text(radios.get(0), "id"), "\"1\"").status())
        .isEqualTo(204);
    assertThat(operator.get(path(service)).status()).isEqualTo(404);
    assertThat(records(service, 3).getLast().value()).isNull();
  }

  @Test
  void databaseItselfRefusesAGroupThatNeedsMoreThanItHas() {
    JsonNode service = service(plan("Emergency"));

    assertThatThrownBy(
            () ->
                TenantContext.run(
                    VELDMARK,
                    () ->
                        transaction.executeWithoutResult(
                            begun ->
                                database
                                    .sql(
                                        """
                                        insert into redundancy_group
                                          (id, tenant_id, service_id, name, min_up)
                                        values (gen_random_uuid(), ?, ?::uuid, 'empty', 1)
                                        """)
                                    .params(VELDMARK, text(service, "id"))
                                    .update())))
        .rootCause()
        .hasMessageContaining("more members than it has");
  }

  @Test
  void changesStandInTheAudit() {
    Calls admin =
        new Calls(engineer.client(), TestIdentity.shared().staff(VELDMARK, "tenant_admin"));
    JsonNode service = service(plan("Emergency"));
    engineer.put(path(service) + "/dependencies", "\"1\"", needs(group("one", 1, radios(1))));
    engineer.patch(path(service), "\"2\"", Map.of("name", "Calls"));
    engineer.delete(path(service), "\"3\"");

    JsonNode entries =
        admin
            .get("/api/inventory/v1/audit-events?objectId=" + text(service, "id"))
            .body()
            .get("items");

    assertThat(entries.findValuesAsString("action"))
        .containsExactly(
            "service.removed", "service.changed", "service.dependencies-set", "service.created");
    assertThat(entries.get(2).get("after").get("groups").get(0).get("minUp").asInt()).isOne();
  }

  private void needsService(JsonNode service, JsonNode provider) {
    Answer set =
        engineer.put(
            path(service) + "/dependencies", tagOf(service), needs(serviceGroup(provider)));
    assertThat(set.status()).as(set.body().toString()).isEqualTo(200);
  }

  private String tagOf(JsonNode service) {
    return String.valueOf(engineer.get(path(service)).tag());
  }

  private JsonNode service(Map<String, Object> wanted) {
    Answer made = engineer.post(SERVICES, wanted);
    assertThat(made.status()).as(made.body().toString()).isEqualTo(201);
    return made.body();
  }

  private List<JsonNode> radios(int count) {
    JsonNode region = engineer.made(Map.of("kind", "REGION", "name", code()));
    JsonNode site =
        engineer.made(Map.of("kind", "SITE", "name", "S", "parentId", text(region, "id")));
    return IntStream.range(0, count)
        .mapToObj(
            number ->
                engineer.made(
                    Map.of(
                        "kind",
                        "MANAGED_ELEMENT",
                        "role",
                        "GNODEB",
                        "name",
                        "GNB-" + number,
                        "parentId",
                        text(site, "id"))))
        .toList();
  }

  private static Map<String, Object> plan(String name) {
    return new HashMap<>(
        Map.of("name", name, "code", code(), "kind", "CUSTOMER", "criticality", "emergency"));
  }

  private static Map<String, Object> needs(Map<?, ?>... groups) {
    return Map.of("groups", Arrays.stream(groups).toList());
  }

  private static Map<String, Object> group(String name, int minUp, List<JsonNode> resources) {
    return group(name, minUp, "RESOURCE", resources.stream());
  }

  private static Map<String, Object> serviceGroup(JsonNode service) {
    return group("services", 1, "SERVICE", Stream.of(service));
  }

  private static Map<String, Object> group(
      String name, int minUp, String type, Stream<JsonNode> providers) {
    return Map.of(
        "name",
        name,
        "minUp",
        minUp,
        "providers",
        providers.map(one -> Map.of("type", type, "id", text(one, "id"))).toList());
  }

  private static List<ConsumerRecord<String, String>> records(JsonNode service, int atLeast) {
    return records(SERVICE_CHANGED, service, atLeast);
  }

  private static List<ConsumerRecord<String, String>> relationRecords(JsonNode one, int atLeast) {
    return records("inventory.relation-changed.v1", one, atLeast);
  }

  private static List<ConsumerRecord<String, String>> records(
      String topic, JsonNode object, int atLeast) {
    String id = text(object, "id");
    await().atMost(PATIENCE).until(() -> TopicRecords.of(topic, VELDMARK, id).size() >= atLeast);
    return TopicRecords.of(topic, VELDMARK, id);
  }

  private static JsonNode schema() {
    return Calls.JSON.readTree(
        PinnedImages.REPOSITORY
            .resolve("contracts/events/" + SERVICE_CHANGED + ".schema.json")
            .toFile());
  }

  private static List<String> names(JsonNode list) {
    JsonNode items = list.isArray() ? list : list.get("items");
    return items.valueStream().map(item -> text(item, "name")).toList();
  }

  private static String path(JsonNode service) {
    return SERVICES + "/" + text(service, "id");
  }

  private static String text(JsonNode node, String field) {
    return node.get(field).asString();
  }

  private static String code() {
    return "T-" + UUID.randomUUID().toString().substring(0, 13).toUpperCase(Locale.ROOT);
  }
}
