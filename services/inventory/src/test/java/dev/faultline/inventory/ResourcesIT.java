package dev.faultline.inventory;

import static dev.faultline.inventory.Calls.RELATIONS;
import static dev.faultline.inventory.Calls.RESOURCES;
import static dev.faultline.platformtest.TestIdentity.OSTREL;
import static dev.faultline.platformtest.TestIdentity.VELDMARK;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import dev.faultline.inventory.Calls.Answer;
import dev.faultline.inventory.application.ResourceStore;
import dev.faultline.platform.tenancy.TenantContext;
import dev.faultline.platformtest.PinnedImages;
import dev.faultline.platformtest.TestIdentity;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.IntStream;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureRestTestClient;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.web.servlet.client.RestTestClient;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;

@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@AutoConfigureRestTestClient
@ContextConfiguration(initializers = InventoryServices.class)
class ResourcesIT {

  private static final String RESOURCE_CHANGED = "inventory.resource-changed.v1";
  private static final String RELATION_CHANGED = "inventory.relation-changed.v1";
  private static final Duration PATIENCE = Duration.ofSeconds(30);

  private final Calls engineer;
  private final Calls operator;
  private final Calls stranger;

  @Autowired private ResourceStore resources;
  @Autowired private TransactionTemplate transaction;

  @Autowired
  ResourcesIT(RestTestClient client) {
    TestIdentity people = TestIdentity.shared();
    engineer = new Calls(client, people.staff(VELDMARK, "network_engineer"));
    operator = new Calls(client, people.staff(VELDMARK, "noc_operator"));
    stranger = new Calls(client, people.staff(OSTREL, "network_engineer"));
  }

  @Test
  void newElementIsReadAnnouncedAndWrittenIntoTheHistory() {
    JsonNode site = site();
    String name = fresh("AGG");
    Map<String, Object> wanted = element(site, name);
    wanted.put("vendor", "Acme");
    wanted.put("serial", serial());
    wanted.put("management", Map.of("address", address()));
    wanted.put("planned", Map.of("rackUnit", 12, "note", "left"));

    Answer made = engineer.post(RESOURCES, wanted);

    assertThat(made.status()).as(made.body().toString()).isEqualTo(201);
    assertThat(made.tag()).isEqualTo("\"1\"");
    JsonNode element = made.body();
    assertThat(element.get("dn").asString())
        .isEqualTo(site.get("dn").asString() + "/ManagedElement=" + name);
    assertThat(element.get("siteId")).isEqualTo(site.get("id"));
    assertThat(element.get("elementId")).isEqualTo(element.get("id"));
    assertThat(element.get("management").get("port").asInt()).isEqualTo(161);
    assertThat(element.get("planned").get("rackUnit").asInt()).isEqualTo(12);
    assertThat(element.get("observed").isNull()).isTrue();
    assertThat(operator.get(path(element)).body()).isEqualTo(element);
    JsonNode past = operator.get(path(element) + "/history").body().get("items");
    assertThat(past).hasSize(1);
    assertThat(past.get(0).get("resource")).isEqualTo(element);
    assertThat(past.get(0).get("actorName").asString()).isEqualTo("test.person");
    ConsumerRecord<String, String> record = records(RESOURCE_CHANGED, element, 1).getFirst();
    assertFollowsItsSchema(record);
    JsonNode state = Calls.JSON.readTree(record.value());
    assertThat(state.get("dn")).isEqualTo(element.get("dn"));
    assertThat(state.get("siteId")).isEqualTo(site.get("id"));
    assertThat(state.get("elementId")).isEqualTo(element.get("id"));
    assertThat(state.get("management")).isEqualTo(element.get("management"));
    assertThat(state.get("lifecycle").asString()).isEqualTo("planned");
  }

  @Test
  void f05T04_everyPastStateComesBack() {
    JsonNode element = engineer.made(element(site(), fresh("AGG")));
    engineer.patch(path(element), "\"1\"", Map.of("vendor", "First"));
    engineer.patch(path(element), "\"2\"", Map.of("vendor", "Second"));

    JsonNode past = operator.get(path(element) + "/history").body().get("items");

    assertThat(past.findValuesAsString("vendor")).containsExactly("Second", "First", "");
    Instant first = Instant.parse(past.get(1).get("validFrom").asString());
    Instant second = Instant.parse(past.get(0).get("validFrom").asString());
    assertThat(past.get(1).get("validTo")).isEqualTo(past.get(0).get("validFrom"));
    assertThat(vendorAt(element, first)).isEqualTo("First");
    assertThat(vendorAt(element, second.minusNanos(1_000))).isEqualTo("First");
    assertThat(vendorAt(element, second)).isEqualTo("Second");
    assertThat(vendorAt(element, Instant.parse("9999-12-31T00:00:00Z"))).isEqualTo("Second");
    Answer before = at(element, Instant.parse("2020-01-01T00:00:00Z"));
    assertThat(before.status()).isEqualTo(404);
    assertThat(before.code()).isEqualTo("resource-not-found");
    assertThat(at(element, second).tag()).isNull();
    assertThat(operator.get(path(element) + "?asOf=yesterday").status()).isEqualTo(422);
  }

  @Test
  void changeKeepsWhatItDoesNotNameAndEmptiesWhatIsNull() {
    Map<String, Object> wanted = element(site(), fresh("AGG"));
    wanted.put("vendor", "Acme");
    wanted.put("model", "X1");
    wanted.put("management", Map.of("address", address()));
    JsonNode element = engineer.made(wanted);
    Map<String, Object> change = new HashMap<>();
    change.put("vendor", null);
    change.put("management", null);

    Answer changed = engineer.patch(path(element), "\"1\"", change);

    assertThat(changed.status()).isEqualTo(200);
    assertThat(changed.tag()).isEqualTo("\"2\"");
    assertThat(changed.body().get("vendor").isNull()).isTrue();
    assertThat(changed.body().get("management").isNull()).isTrue();
    assertThat(changed.body().get("model").asString()).isEqualTo("X1");
    assertThat(operator.get(path(element)).body()).isEqualTo(changed.body());
  }

  @Test
  void changeThatChangesNothingMakesNoNewVersion() {
    JsonNode element = engineer.made(element(site(), fresh("AGG")));

    Answer same = engineer.patch(path(element), "\"1\"", Map.of("name", text(element, "name")));

    assertThat(same.tag()).isEqualTo("\"1\"");
    assertThat(operator.get(path(element) + "/history").body().get("items")).hasSize(1);
  }

  @Test
  void secondOfTwoPeopleIsToldAndChangesNothing() {
    JsonNode element = engineer.made(element(site(), fresh("AGG")));
    engineer.patch(path(element), "\"1\"", Map.of("vendor", "First"));

    Answer late = engineer.patch(path(element), "\"1\"", Map.of("vendor", "Late"));

    assertThat(late.status()).isEqualTo(412);
    assertThat(operator.get(path(element)).body().get("vendor").asString()).isEqualTo("First");
    assertThat(engineer.delete(path(element), "\"1\"").status()).isEqualTo(412);
  }

  @Test
  void f05T11_nameIsFreeAgainAfterTheRemoval() {
    JsonNode site = site();
    Map<String, Object> wanted = element(site, fresh("AGG"));
    wanted.put("serial", serial());
    wanted.put("management", Map.of("address", address()));
    JsonNode first = engineer.made(wanted);

    Answer gone = engineer.delete(path(first), "\"1\"");
    JsonNode second = engineer.made(wanted);

    assertThat(gone.status()).as(gone.body().toString()).isEqualTo(204);
    assertThat(second.get("id")).isNotEqualTo(first.get("id"));
    assertThat(
            operator
                .get(path(first) + "/history")
                .body()
                .get("items")
                .findValuesAsString("lifecycle"))
        .containsExactly("removed", "planned");
    assertThat(operator.get(path(second) + "/history").body().get("items")).hasSize(1);
    assertThat(names(operator.get(path(site) + "/children").body()))
        .containsExactly(text(second, "name"));
    assertThat(engineer.patch(path(first), "\"2\"", Map.of("vendor", "A")).code())
        .isEqualTo("resource-removed");
    assertThat(records(RESOURCE_CHANGED, first, 2))
        .extracting(record -> Calls.JSON.readTree(record.value()).get("lifecycle").asString())
        .containsExactly("planned", "removed");
  }

  @Test
  void whatIsInUseStaysAndNamesItsFirstTwentyUsers() {
    JsonNode site = site();
    IntStream.range(0, 21).forEach(number -> engineer.made(element(site, fresh("AGG"))));

    Answer refused = engineer.delete(path(site), "\"1\"");

    assertThat(refused.status()).isEqualTo(409);
    assertThat(refused.code()).isEqualTo("in-use");
    assertThat(refused.body().get("users")).hasSize(20);
    assertThat(refused.body().get("users").get(0).get("kind").asString())
        .isEqualTo("MANAGED_ELEMENT");
  }

  @Test
  void installedElementIsNotRemovedInOneStep() {
    JsonNode element = engineer.made(element(site(), fresh("AGG")));
    engineer.patch(path(element), "\"1\"", Map.of("lifecycle", "installed"));

    assertThat(engineer.delete(path(element), "\"2\"").code()).isEqualTo("lifecycle-step");
    assertThat(engineer.patch(path(element), "\"2\"", Map.of("lifecycle", "planned")).code())
        .isEqualTo("lifecycle-step");
    engineer.patch(path(element), "\"2\"", Map.of("lifecycle", "pendingRemoval"));
    assertThat(engineer.delete(path(element), "\"3\"").status()).isEqualTo(204);
  }

  @Test
  void placeOfTheParentIsChecked() {
    JsonNode site = site();
    JsonNode element = engineer.made(element(site, fresh("AGG")));
    JsonNode theirs = stranger.made(Map.of("kind", "REGION", "name", fresh("R")));

    Answer wrongKind =
        engineer.post(
            RESOURCES, Map.of("kind", "CELL", "name", "c1", "parentId", text(element, "id")));
    Answer foreign =
        engineer.post(
            RESOURCES, Map.of("kind", "SITE", "name", "s", "parentId", text(theirs, "id")));
    Answer nobody =
        engineer.post(
            RESOURCES,
            Map.of("kind", "SITE", "name", "s", "parentId", UUID.randomUUID().toString()));
    Answer cycle = engineer.patch(path(site), "\"1\"", Map.of("parentId", text(element, "id")));

    assertThat(wrongKind.status()).isEqualTo(422);
    assertThat(wrongKind.code()).isEqualTo("invalid-parent");
    assertThat(foreign.code()).isEqualTo("unknown-parent");
    assertThat(foreign.body().get("detail")).isEqualTo(nobody.body().get("detail"));
    assertThat(foreign.status()).isEqualTo(422);
    assertThat(cycle.status()).isEqualTo(422);
    assertThat(cycle.code()).isEqualTo("containment-cycle");
    assertThat(engineer.post(RESOURCES, Map.of("kind", "SITE", "name", "s")).code())
        .isEqualTo("invalid-parent");
  }

  @Test
  void nameSerialAndAddressAreUsedOnce() {
    JsonNode site = site();
    Map<String, Object> first = element(site, fresh("AGG"));
    first.put("serial", serial());
    first.put("management", Map.of("address", address(), "port", 10_001));
    engineer.made(first);
    Map<String, Object> sameSerial = element(site, fresh("AGG"));
    sameSerial.put("serial", first.get("serial"));
    Map<String, Object> sameAddress = element(site, fresh("AGG"));
    sameAddress.put("management", first.get("management"));

    assertThat(engineer.post(RESOURCES, element(site, (String) first.get("name"))).code())
        .isEqualTo("name-taken");
    assertThat(engineer.post(RESOURCES, sameSerial).code()).isEqualTo("serial-taken");
    assertThat(engineer.post(RESOURCES, sameAddress).code()).isEqualTo("address-taken");
    assertThat(engineer.post(RESOURCES, sameAddress).status()).isEqualTo(409);
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "{\"kind\":\"SITE\"}|422|/name",
        "{\"kind\":\"HOUSE\",\"name\":\"a\"}|400|/kind",
        "{\"kind\":\"REGION\",\"name\":5}|400|/name",
        "{\"kind\":\"REGION\",\"name\":\"a/b\"}|422|/name",
        "{\"kind\":\"REGION\",\"name\":\"a\",\"lifecycle\":\"removed\"}|422|/lifecycle",
        "{\"kind\":\"REGION\",\"name\":\"a\",\"parentId\":\"1-1-1-1-1\"}|400|/parentId",
        "{\"kind\":\"REGION\",\"name\":\"a\",\"parentId\":null}|400|/parentId",
        "{\"kind\":\"REGION\",\"name\":\"a\",\"management\":7}|400|/management",
        "{\"kind\":\"REGION\",\"name\":\"a\",\"management\":{\"port\":1.5}}|400|/management/port",
        "{\"kind\":\"REGION\",\"name\":\"a\",\"management\":{\"port\":null}}|400|/management/port",
        "{\"kind\":\"REGION\",\"name\":\"a\",\"planned\":{\"x\":[1]}}|422|/planned",
        "{\"kind\":\"REGION\",\"name\":\"a\",\"planned\":{\"x\":1.5}}|422|/planned"
      })
  void wrongFieldIsNamed(String body, int status, String pointer) {
    Answer refused = engineer.post(RESOURCES, Calls.JSON.readTree(body));

    assertThat(refused.status()).as(refused.body().toString()).isEqualTo(status);
    assertThat(refused.body().get("errors").findValuesAsString("pointer")).containsExactly(pointer);
  }

  @Test
  void bodyMustBeAnObject() {
    assertThat(engineer.post(RESOURCES, List.of(1)).status()).isEqualTo(400);
    assertThat(engineer.post(RESOURCES, "text").status()).isEqualTo(400);
  }

  @Test
  void listIsNarrowedByWhatIsAsked() {
    JsonNode site = site();
    JsonNode other = site();
    String name = fresh("AGG");
    JsonNode element = engineer.made(element(site, name + "-1"));
    engineer.made(element(site, name + "-2"));
    engineer.made(element(other, name + "-3"));
    engineer.made(Map.of("kind", "PORT", "name", name + "-4", "parentId", text(element, "id")));
    engineer.delete(path(engineer.made(element(site, name + "-5"))), "\"1\"");

    assertThat(list("name=" + name))
        .containsExactly(name + "-1", name + "-2", name + "-3", name + "-4");
    assertThat(list("name=" + name + "&kind=PORT")).containsExactly(name + "-4");
    assertThat(list("name=" + name + "&role=AGG_ROUTER"))
        .containsExactly(name + "-1", name + "-2", name + "-3");
    assertThat(list("name=" + name + "&role=OLT")).isEmpty();
    assertThat(list("name=" + name + "&lifecycle=removed")).containsExactly(name + "-5");
    assertThat(list("site=" + text(site, "id")))
        .containsExactly(name + "-1", name + "-2", name + "-4", text(site, "name"));
    assertThat(names(stranger.get(RESOURCES + "?name=" + name).body())).isEmpty();
  }

  @Test
  void pagesFollowEachOtherWithoutGapOrRepetition() {
    JsonNode site = site();
    String name = fresh("é");
    IntStream.range(0, 5).forEach(number -> engineer.made(element(site, name + number)));
    List<String> read = new ArrayList<>();
    String cursor = "";
    do {
      JsonNode page = operator.get(path(site) + "/children?limit=2" + cursor).body();
      read.addAll(names(page));
      cursor =
          page.get("nextCursor").isNull() ? null : "&cursor=" + page.get("nextCursor").asString();
    } while (cursor != null);

    assertThat(read)
        .containsExactlyElementsOf(IntStream.range(0, 5).mapToObj(one -> name + one).toList());
    JsonNode element = operator.get(path(site) + "/children?limit=1").body().get("items").get(0);
    engineer.patch(path(element), "\"1\"", Map.of("vendor", "A"));
    JsonNode newest = operator.get(path(element) + "/history?limit=1").body();
    JsonNode older =
        operator
            .get(path(element) + "/history?limit=1&cursor=" + newest.get("nextCursor").asString())
            .body();
    assertThat(older.get("items").get(0).get("resource").get("version").asInt()).isEqualTo(1);
    assertThat(older.get("nextCursor").isNull()).isTrue();
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "limit=0",
        "limit=201",
        "kind=HOUSE",
        "role=X",
        "lifecycle=gone",
        "name=a/b",
        "name=\0",
        "site=x",
        "site="
      })
  void parametersOutsideTheirLimitsAreRefused(String query) {
    assertThat(operator.get(RESOURCES + "?" + query).status()).isEqualTo(400);
  }

  @ParameterizedTest
  @ValueSource(strings = {"cursor=%", "cursor=QUJD", "cursor=", "cursor=\0"})
  void cursorOfSomethingElseIsRefused(String query) {
    assertThat(operator.get(RESOURCES + "?" + query).status()).isEqualTo(422);
  }

  @Test
  void cableJoinsTwoPortsAndNoThird() {
    JsonNode element = engineer.made(element(site(), fresh("AGG")));
    List<String> ports =
        IntStream.range(0, 3)
            .mapToObj(
                number ->
                    text(
                        engineer.made(
                            Map.of(
                                "kind",
                                "PORT",
                                "name",
                                "p" + number,
                                "parentId",
                                text(element, "id"))),
                        "id"))
            .toList();
    JsonNode fibre = engineer.made(Map.of("kind", "FIBRE", "name", fresh("FIB")));

    Answer first = join("CONNECTS", text(fibre, "id"), ports.get(0));
    Answer turned = join("CONNECTS", ports.get(1), text(fibre, "id"));

    assertThat(first.status()).as(first.body().toString()).isEqualTo(201);
    assertThat(turned.body().get("fromId")).isEqualTo(fibre.get("id"));
    assertThat(join("CONNECTS", text(fibre, "id"), ports.get(2)).code())
        .isEqualTo("too-many-relations");
    assertThat(join("CONNECTS", ports.get(0), ports.get(1)).status()).isEqualTo(201);
    Answer again = join("CONNECTS", ports.get(1), ports.get(0));
    assertThat(again.status()).isEqualTo(409);
    assertThat(again.code()).isEqualTo("relation-exists");
    JsonNode seen = operator.get(RESOURCES + "/" + ports.get(0) + "/relations").body().get("items");
    assertThat(seen.get(0).get("other").get("name")).isEqualTo(fibre.get("name"));
    assertThat(seen).hasSize(2);
    for (String port : ports.subList(0, 2)) {
      assertThat(engineer.delete(RESOURCES + "/" + port, "\"1\"").code()).isEqualTo("in-use");
    }
  }

  @Test
  void relationsOfTheWrongKindOrWithAStrangerAreRefused() {
    JsonNode site = site();
    JsonNode element = engineer.made(element(site, fresh("AGG")));
    JsonNode theirs = stranger.made(Map.of("kind", "REGION", "name", fresh("R")));

    Answer wrong = join("POWERED_BY", text(element, "id"), text(site, "id"));
    Answer foreign = join("POWERED_BY", text(element, "id"), text(theirs, "id"));
    Answer itself = join("POWERED_BY", text(element, "id"), text(element, "id"));

    assertThat(wrong.code()).isEqualTo("invalid-relation");
    assertThat(foreign.code()).isEqualTo("unknown-resource");
    assertThat(foreign.status()).isEqualTo(422);
    assertThat(itself.code()).isEqualTo("invalid-relation");
    assertThat(engineer.post(RELATIONS, Map.of()).body().get("errors")).hasSize(3);
  }

  @Test
  void elementHasTwoPowerUnitsAtMostAndTakesTheRelationsWithIt() {
    JsonNode site = site();
    JsonNode element = engineer.made(element(site, fresh("AGG")));
    List<JsonNode> units =
        IntStream.range(0, 3)
            .mapToObj(
                number ->
                    engineer.made(
                        Map.of(
                            "kind",
                            "POWER_UNIT",
                            "name",
                            "PWR-" + number,
                            "parentId",
                            text(site, "id"))))
            .toList();
    JsonNode first = join("POWERED_BY", text(element, "id"), text(units.get(0), "id")).body();
    join("POWERED_BY", text(element, "id"), text(units.get(1), "id"));

    assertThat(join("POWERED_BY", text(element, "id"), text(units.get(2), "id")).code())
        .isEqualTo("too-many-relations");
    assertThat(engineer.delete(path(units.get(0)), "\"1\"").code()).isEqualTo("in-use");
    assertThat(engineer.delete(path(element), "\"1\"").status()).isEqualTo(204);
    assertThat(engineer.delete(path(units.get(0)), "\"1\"").status()).isEqualTo(204);
    assertThat(operator.get(path(element) + "/relations").body().get("items")).isEmpty();
    assertThat(records(RELATION_CHANGED, first, 2))
        .allSatisfy(ResourcesIT::assertFollowsItsSchema)
        .extracting(record -> Calls.JSON.readTree(record.value()))
        .extracting(state -> state.get("deleted") + " " + state.get("version"))
        .containsExactly("false 1", "true 2");
  }

  @Test
  void relationIsSeenAsItWasAndMayBeMadeAgain() {
    JsonNode site = site();
    JsonNode element = engineer.made(element(site, fresh("AGG")));
    String from = text(element, "id");
    JsonNode unit =
        engineer.made(
            Map.of("kind", "POWER_UNIT", "name", fresh("PSU"), "parentId", text(site, "id")));
    String to = text(unit, "id");
    Instant before = Instant.now();
    JsonNode relation = join("POWERED_BY", from, to).body();
    Instant during = Instant.now();

    Answer gone = engineer.delete(RELATIONS + "/" + text(relation, "id"), "\"1\"");

    assertThat(gone.status()).as(gone.body().toString()).isEqualTo(204);
    String relations = path(element) + "/relations";
    assertThat(operator.get(relations).body().get("items")).isEmpty();
    engineer.patch(path(unit), "\"1\"", Map.of("name", fresh("PSU")));
    JsonNode past = operator.get(relations + "?asOf=" + during).body().get("items");
    assertThat(past).hasSize(1);
    assertThat(past.get(0).get("other").get("dn")).isEqualTo(unit.get("dn"));
    assertThat(operator.get(relations + "?asOf=" + before).body().get("items")).isEmpty();
    assertThat(join("POWERED_BY", from, to).status()).isEqualTo(201);
    assertThat(engineer.delete(RELATIONS + "/" + text(relation, "id"), "\"1\"").status())
        .isEqualTo(404);
  }

  @Test
  void strangerSeesNothing() {
    JsonNode site = site();

    assertThat(stranger.get(path(site)).status()).isEqualTo(404);
    assertThat(stranger.get(path(site) + "/children").status()).isEqualTo(404);
    assertThat(stranger.get(path(site) + "/history").status()).isEqualTo(404);
    assertThat(stranger.get(path(site) + "/relations").status()).isEqualTo(404);
    assertThat(at(stranger, site, Instant.now()).status()).isEqualTo(404);
    assertThat(stranger.patch(path(site), "\"1\"", Map.of("name", "x")).status()).isEqualTo(404);
    assertThat(stranger.delete(path(site), "\"1\"").status()).isEqualTo(404);
  }

  @Test
  void changesAreInTheAudit() {
    Calls admin =
        new Calls(engineer.client(), TestIdentity.shared().staff(VELDMARK, "tenant_admin"));
    JsonNode element = engineer.made(element(site(), fresh("AGG")));
    engineer.patch(path(element), "\"1\"", Map.of("vendor", "Acme"));
    engineer.delete(path(element), "\"2\"");

    JsonNode entries =
        admin
            .get("/api/inventory/v1/audit-events?objectId=" + text(element, "id"))
            .body()
            .get("items");

    assertThat(entries.findValuesAsString("action"))
        .containsExactly("resource.removed", "resource.changed", "resource.created");
    assertThat(entries.get(1).get("after").get("vendor").asString()).isEqualTo("Acme");
    assertThat(entries.get(1).get("before").get("dn")).isEqualTo(element.get("dn"));
  }

  @Test
  void kindAndRoleNeverChange() {
    JsonNode element = engineer.made(element(site(), fresh("AGG")));

    assertThat(engineer.patch(path(element), "\"1\"", Map.of("role", "OLT")).status())
        .isEqualTo(422);
    assertThat(engineer.patch(path(element), "\"1\"", Map.of("kind", "SITE")).status())
        .isEqualTo(422);
  }

  @Test
  void whoWaitsTooLongForAnotherChangeIsAskedToTryAgain() {
    Answer refused =
        TenantContext.call(
            OSTREL,
            () ->
                transaction.execute(
                    begun -> {
                      resources.lockTree(OSTREL);
                      return stranger.post(RESOURCES, Map.of("kind", "REGION", "name", fresh("R")));
                    }));

    assertThat(refused.status()).isEqualTo(503);
    assertThat(refused.code()).isEqualTo("busy");
  }

  private List<String> list(String query) {
    return names(operator.get(RESOURCES + "?" + query).body());
  }

  private static List<String> names(JsonNode page) {
    return page.get("items").valueStream().map(item -> text(item, "name")).toList();
  }

  private Answer join(String type, String from, String to) {
    return engineer.post(RELATIONS, Map.of("type", type, "fromId", from, "toId", to));
  }

  private String vendorAt(JsonNode resource, Instant moment) {
    return at(resource, moment).body().get("vendor").asString();
  }

  private Answer at(JsonNode resource, Instant moment) {
    return at(operator, resource, moment);
  }

  private static Answer at(Calls who, JsonNode resource, Instant moment) {
    return who.get(path(resource) + "?asOf=" + moment);
  }

  private JsonNode site() {
    JsonNode region = engineer.made(Map.of("kind", "REGION", "name", fresh("R")));
    return engineer.made(
        Map.of("kind", "SITE", "name", fresh("S"), "parentId", text(region, "id")));
  }

  private static Map<String, Object> element(JsonNode site, String name) {
    return new HashMap<>(
        Map.of(
            "kind",
            "MANAGED_ELEMENT",
            "role",
            "AGG_ROUTER",
            "name",
            name,
            "parentId",
            text(site, "id")));
  }

  private static List<ConsumerRecord<String, String>> records(
      String topic, JsonNode object, int atLeast) {
    String id = text(object, "id");
    await().atMost(PATIENCE).until(() -> TopicRecords.of(topic, VELDMARK, id).size() >= atLeast);
    return TopicRecords.of(topic, VELDMARK, id);
  }

  private static void assertFollowsItsSchema(ConsumerRecord<String, String> record) {
    JsonNode schema =
        Calls.JSON.readTree(
            PinnedImages.REPOSITORY
                .resolve("contracts/events/" + record.topic() + ".schema.json")
                .toFile());
    assertThat(Calls.JSON.readTree(record.value()).propertyNames())
        .containsExactlyInAnyOrderElementsOf(schema.get("properties").propertyNames());
  }

  private static String path(JsonNode resource) {
    return RESOURCES + "/" + text(resource, "id");
  }

  private static String text(JsonNode node, String field) {
    return node.get(field).asString();
  }

  private static String fresh(String kind) {
    return kind + "-" + UUID.randomUUID().toString().substring(0, 13);
  }

  private static String serial() {
    return UUID.randomUUID().toString();
  }

  private static String address() {
    byte[] parts = UUID.randomUUID().toString().getBytes();
    return "10." + parts[0] + "." + (parts[1] + parts[2]) + "." + (parts[3] + parts[4] - 40);
  }
}
