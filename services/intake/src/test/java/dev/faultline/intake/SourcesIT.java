package dev.faultline.intake;

import static org.assertj.core.api.Assertions.assertThat;

import dev.faultline.intake.Calls.Answer;
import dev.faultline.intake.application.Position;
import dev.faultline.intake.application.SourceStore.Element;
import dev.faultline.intake.application.Sources;
import dev.faultline.intake.domain.SourceChannel;
import dev.faultline.intake.domain.SourcePlan;
import dev.faultline.platform.tenancy.TenantContext;
import dev.faultline.platformtest.TestIdentity;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import tools.jackson.databind.JsonNode;

@ExtendWith(OutputCaptureExtension.class)
class SourcesIT extends RegistryTest {

  @Autowired private Sources sources;

  @Test
  void f08T11_engineBelongsToTheFirstOperatorWhateverTheOtherSends() {
    Calls veldmark = admin(operator(false));
    Calls ostrel = admin(operator(false));
    String engine = engine();
    String id =
        veldmark
            .made(Calls.SOURCES, trap("NR-AGG-03", profileOf(veldmark, "nms"), engine))
            .get("id")
            .asString();

    for (String user : List.of("nms", "other-user")) {
      Answer refused =
          ostrel.post(Calls.SOURCES, trap("OS-AGG-01", profileOf(ostrel, user), engine));
      refused(refused, 409, "binding-taken");
      assertThat(refused.body().toString()).doesNotContain("NR-AGG-03").doesNotContain(id);
    }
    String inform =
        ostrel
            .made(Calls.SOURCES, inform("OS-AGG-01", profileOf(ostrel, "third")))
            .get("id")
            .asString();
    refused(
        ostrel.put(
            Calls.SOURCES + "/" + inform,
            "\"1\"",
            trap("OS-AGG-01", profileOf(ostrel, "fourth"), engine.toUpperCase())),
        409,
        "binding-taken");
    assertThat(ostrel.get(Calls.SOURCES).body().get("items").findValuesAsString("name"))
        .containsExactly("OS-AGG-01");
    refused(ostrel.get(Calls.SOURCES + "/" + id), 404, "source-not-found");
    refused(ostrel.delete(Calls.SOURCES + "/" + id, "\"1\""), 404, "source-not-found");
    assertThat(veldmark.get(Calls.SOURCES + "/" + id).status()).isEqualTo(200);
  }

  @Test
  void f08T12_eachInformSourceGetsItsOwnUserAndKeepsIt() {
    Calls veldmark = admin(operator(false));
    Calls ostrel = admin(operator(false));
    JsonNode one = veldmark.made(Calls.SOURCES, inform("NR-AGG-03", profileOf(veldmark, "nms")));
    JsonNode other = ostrel.made(Calls.SOURCES, inform("NR-AGG-03", profileOf(ostrel, "nms")));

    String user = one.get("informUser").asString();
    assertThat(user).matches("fl[a-z0-9]{10}");
    assertThat(other.get("informUser").asString()).matches("fl[a-z0-9]{10}").isNotEqualTo(user);
    Answer changed =
        veldmark.put(
            Calls.SOURCES + "/" + one.get("id").asString(),
            "\"1\"",
            with(
                inform("NR-AGG-04", one.get("profileId").asString()),
                Map.of("expectedIntervalSeconds", 300)));
    assertThat(changed.tag()).isEqualTo("\"2\"");
    assertThat(changed.body().get("informUser").asString()).isEqualTo(user);
  }

  @Test
  void f08T14_version2cNeedsTheSettingAndAnAddressOfTheOperator() {
    UUID tenant = operator(true);
    UUID strict = operator(false);
    Calls admin = admin(tenant);
    String mine = block();
    String theirs = block();
    assertThat(setRanges(tenant, List.of(mine + "0/24")).status()).isEqualTo(200);
    assertThat(setRanges(strict, List.of(theirs + "0/24")).status()).isEqualTo(200);

    refused(
        admin.post(Calls.SOURCES, v2c("NR-OLD-1", theirs + "7")),
        "address-not-yours",
        "/v2cAddress");
    refused(
        admin(strict).post(Calls.SOURCES, v2c("NR-OLD-1", theirs + "7")),
        "legacy-snmp-off",
        "/v2cAddress");
    JsonNode made = admin.made(Calls.SOURCES, v2c("NR-OLD-1", mine + "7"));
    assertThat(made.get("trust").asString()).isEqualTo("LOW");
    assertThat(made.get("v2cAddress").asString()).isEqualTo(mine + "7");
    refused(admin.post(Calls.SOURCES, v2c("NR-OLD-2", mine + "7")), 409, "binding-taken");
  }

  @Test
  void f09T08_syslogSourceIsAHostAtAnAddressOfTheOperator() {
    UUID tenant = operator(false);
    Calls admin = admin(tenant);
    String mine = block();
    setRanges(tenant, List.of(mine + "0/24"));
    Map<String, Object> wanted = syslog("NR-ACC-010", "NR-ACC-010", mine + "7");

    JsonNode made = admin.made(Calls.SOURCES, wanted);

    assertThat(made.get("trust").asString()).isEqualTo("LOW");
    assertThat(made.get("syslog"))
        .isEqualTo(
            Calls.JSON.valueToTree(
                Map.of("host", "nr-acc-010", "address", mine + "7", "zone", "UTC")));
    assertThat(binding(tenant)).isEqualTo("nr-acc-010@" + mine + "7");
    refused(
        admin.post(Calls.SOURCES, syslog("NR-ACC-011", "nr-acc-011", "192.0.2.7")),
        "address-not-yours",
        "/syslog/address");
    refused(
        admin.post(Calls.SOURCES, syslog("NR-ACC-011", "nr-acc-010", mine + "7")),
        409,
        "binding-taken");
    refused(admin.post(Calls.SOURCES, without(wanted, "syslog")), "validation", "/syslog");

    String path = path(made);
    Map<String, Object> lisbon =
        with(
            wanted,
            Map.of(
                "syslog",
                Map.of("host", "nr-acc-010", "address", mine + "8", "zone", "Europe/Lisbon")));
    Answer changed = admin.put(path, "\"1\"", lisbon);
    assertThat(changed.status()).as(changed.body().toString()).isEqualTo(200);
    assertThat(changed.body().get("syslog").get("zone").asString()).isEqualTo("Europe/Lisbon");
    assertThat(binding(tenant)).isEqualTo("nr-acc-010@" + mine + "8");
    assertThat(
            admin.get("/api/intake/v1/audit-events?objectId=" + made.get("id").asString()).body())
        .asString()
        .contains("nr-acc-010@" + mine + "8 Europe/Lisbon");

    setRanges(tenant, List.of());
    refused(
        admin.put(path, "\"2\"", with(lisbon, Map.of("name", "NR-ACC-012"))),
        "address-not-yours",
        "/syslog/address");
    assertThat(admin.put(path, "\"2\"", with(lisbon, Map.of("enabled", false))).tag())
        .isEqualTo("\"3\"");
  }

  @Test
  void f08T10_communityComesBackNowhereAndMovesWithItsSource(CapturedOutput output) {
    UUID tenant = operator(true);
    Calls admin = admin(tenant);
    String mine = block();
    setRanges(tenant, List.of(mine + "0/24"));
    JsonNode made = admin.made(Calls.SOURCES, v2c("NR-OLD-1", mine + "7"));
    String id = made.get("id").asString();
    String before = binding(tenant);

    Answer moved =
        admin.put(
            Calls.SOURCES + "/" + id,
            "\"1\"",
            without(v2c("NR-OLD-1", mine + "8"), "v2cCommunity"));

    assertThat(moved.status()).as(moved.body().toString()).isEqualTo(200);
    assertThat(binding(tenant)).isEqualTo(before.replace(mine + "7", mine + "8"));
    Answer audit = admin.get("/api/intake/v1/audit-events?objectId=" + id);
    assertThat(audit.body().get("items").findValuesAsString("action"))
        .containsExactly("event-source.changed", "event-source.created");
    assertThat(List.of(made, moved.body(), audit.body(), admin.get(Calls.SOURCES).body()))
        .allSatisfy(body -> assertThat(body.toString()).doesNotContain(COMMUNITY));
    assertThat(before).doesNotContain(COMMUNITY);
    assertThat(output.getAll()).doesNotContain(COMMUNITY);
  }

  @Test
  void removedSourceGivesItsEngineAndItsNameFree() {
    Calls veldmark = admin(operator(false));
    Calls ostrel = admin(operator(false));
    String engine = engine();
    String profile = profileOf(veldmark, "nms");
    String id =
        veldmark.made(Calls.SOURCES, trap("NR-AGG-03", profile, engine)).get("id").asString();

    refused(veldmark.post(Calls.SOURCES, inform("NR-AGG-03", profile)), 409, "name-taken");
    refused(veldmark.delete(Calls.SOURCES + "/" + id, "\"2\""), 412, "changed-meanwhile");
    assertThat(veldmark.delete(Calls.SOURCES + "/" + id, "\"1\"").status()).isEqualTo(204);

    assertThat(
            ostrel
                .post(Calls.SOURCES, trap("OS-AGG-01", profileOf(ostrel, "nms"), engine))
                .status())
        .isEqualTo(201);
    assertThat(veldmark.post(Calls.SOURCES, inform("NR-AGG-03", profile)).status()).isEqualTo(201);
  }

  @Test
  void engineAndProfileOfASourceCanChangeAndTheOldEngineIsFree() {
    Calls admin = admin(operator(false));
    String engine = engine();
    String profile = profileOf(admin, "nms");
    String path =
        Calls.SOURCES
            + "/"
            + admin.made(Calls.SOURCES, trap("NR-AGG-03", profile, engine)).get("id").asString();
    String next = engine();

    Answer same = admin.put(path, "\"1\"", trap("NR-AGG-03", profile, engine));
    Answer changed = admin.put(path, "\"1\"", trap("NR-AGG-03", profileOf(admin, "other"), next));

    assertThat(same.tag()).isEqualTo("\"1\"");
    assertThat(changed.tag()).isEqualTo("\"2\"");
    assertThat(changed.body().get("engineId").asString()).isEqualTo(next);
    assertThat(admin.post(Calls.SOURCES, trap("NR-AGG-04", profile, engine)).status())
        .isEqualTo(201);
  }

  @Test
  void sourceOfAnElementNeedsOneOfThisOperatorThatIsStillThere() {
    UUID tenant = operator(false);
    Calls admin = admin(tenant);
    UUID element = learn(tenant, "installed", 1);
    UUID gone = learn(tenant, "removed", 1);
    UUID theirs = learn(operator(false), "installed", 1);
    Map<String, Object> body = inform("NR-AGG-03", profileOf(admin, "nms"));

    JsonNode made = admin.made(Calls.SOURCES, with(body, Map.of("elementId", element)));

    assertThat(made.get("elementId").asString()).isEqualTo(element.toString());
    for (UUID unknown : List.of(gone, theirs, UUID.randomUUID())) {
      refused(
          admin.post(Calls.SOURCES, with(body, Map.of("elementId", unknown))),
          "unknown-element",
          "/elementId");
    }
  }

  @Test
  void oldSourceCanBeSwitchedOffAfterItsWayWasClosedButNotOnAgain() {
    UUID tenant = operator(true);
    Calls admin = admin(tenant);
    String mine = block();
    setRanges(tenant, List.of(mine + "0/24"));
    String signed =
        admin
            .made(Calls.PROFILES, with(profile("Old routers"), Map.of("authProtocol", "SHA_1")))
            .get("id")
            .asString();
    Map<String, Object> off = Map.of("enabled", false);
    Map<String, Object> plain = without(v2c("NR-OLD-1", mine + "7"), "v2cCommunity");
    Map<String, Object> inform = inform("NR-OLD-2", signed);
    String first = path(admin.made(Calls.SOURCES, v2c("NR-OLD-1", mine + "7")));
    String second = path(admin.made(Calls.SOURCES, inform));
    tenants.learn(tenants.find(tenant).orElseThrow(), "{\"allowLegacySnmp\":false}", 2);
    setRanges(tenant, List.of());

    assertThat(admin.put(first, "\"1\"", with(plain, off)).tag()).isEqualTo("\"2\"");
    assertThat(admin.put(second, "\"1\"", with(inform, off)).tag()).isEqualTo("\"2\"");
    for (Map<String, Object> other :
        List.of(
            plain,
            with(plain, Map.of("enabled", false, "v2cAddress", mine + "8")),
            with(plain, Map.of("enabled", false, "v2cCommunity", "other")))) {
      refused(admin.put(first, "\"2\"", other), "legacy-snmp-off", "/v2cAddress");
    }
    refused(admin.put(second, "\"2\"", inform), "legacy-snmp-off", "/profileId");
  }

  @Test
  void sourceKeepsAnElementThatWasRemovedMeanwhile() {
    UUID tenant = operator(false);
    Calls admin = admin(tenant);
    UUID element = learn(tenant, "installed", 1);
    Map<String, Object> body =
        with(inform("NR-AGG-03", profileOf(admin, "nms")), Map.of("elementId", element));
    String path = path(admin.made(Calls.SOURCES, body));
    TenantContext.run(
        tenant,
        () -> sources.learn(List.of(new Element(element, "NR-AGG-03", null, null, "removed", 2))));

    Answer off = admin.put(path, "\"1\"", with(body, Map.of("enabled", false)));

    assertThat(off.status()).as(off.body().toString()).isEqualTo(200);
  }

  private static String path(JsonNode source) {
    return Calls.SOURCES + "/" + source.get("id").asString();
  }

  @Test
  void bodyWithoutTheSwitchIsRefusedAndAFaultNamesItsField() {
    Calls admin = admin(operator(false));
    String profile = profileOf(admin, "nms");

    assertThat(admin.post(Calls.SOURCES, without(inform("NR-AGG-03", profile), "enabled")).status())
        .isIn(400, 422);
    refused(
        admin.post(Calls.SOURCES, without(trap("NR-AGG-03", profile, engine()), "engineId")),
        "validation",
        "/engineId");
  }

  @Test
  void engineerPicksAProfileByItsNameAndLearnsNothingElse() {
    UUID tenant = operator(false);
    String profile = profileOf(admin(tenant), "nms");
    admin(operator(false)).made(Calls.PROFILES, profile("Of another operator"));
    Calls engineer = new Calls(client, TestIdentity.shared().staff(tenant, "network_engineer"));

    JsonNode found = engineer.get("/api/intake/v1/source-profiles").body().get("items");

    assertThat(found).hasSize(1);
    assertThat(found.get(0).propertyNames()).containsExactlyInAnyOrder("id", "name");
    assertThat(found.get(0).get("id").asString()).isEqualTo(profile);
    assertThat(engineer.get(Calls.PROFILES).status()).isEqualTo(403);
  }

  @Test
  void f08_oneAndFiftySourcesNeedTheSameRoundTrips() {
    UUID tenant = operator(false);
    UUID profile = UUID.fromString(profileOf(admin(tenant), "nms"));
    TenantContext.run(
        tenant,
        () -> {
          IntStream.range(0, 50)
              .forEach(number -> sources.create(plan("NR-%02d".formatted(number), profile)));

          List<String> one = trips.during(() -> sources.page(Position.START, 1));
          List<String> many =
              trips.during(() -> assertThat(sources.page(Position.START, 50)).hasSize(50));

          assertThat(many).isEqualTo(one).hasSize(1);
        });
  }

  @Test
  void f08_oneAndFiftyElementsAreLearntInTheSameRoundTrips() {
    TenantContext.run(
        operator(false),
        () -> {
          List<String> one = trips.during(() -> sources.learn(elements(1)));
          List<String> many = trips.during(() -> sources.learn(elements(50)));

          assertThat(many).isEqualTo(one).hasSize(1);
        });
  }

  @Test
  void olderStateOfAnElementChangesNothing() {
    UUID tenant = operator(false);
    UUID id = learn(tenant, "installed", 3);

    TenantContext.run(
        tenant,
        () ->
            sources.learn(
                List.of(
                    new Element(id, "NR-NEW", null, null, "removed", 2),
                    new Element(id, "NR-NEW", null, null, "removed", 1))));

    refusedOrMade(tenant, id, 201);
    TenantContext.run(
        tenant, () -> sources.learn(List.of(new Element(id, "NR-NEW", null, null, "removed", 4))));
    refusedOrMade(tenant, id, 422);
  }

  private void refusedOrMade(UUID tenant, UUID element, int status) {
    Calls admin = admin(tenant);
    String name = "NR-" + UUID.randomUUID();
    Map<String, Object> body = new HashMap<>(inform(name, profileOf(admin, "nms")));
    body.put("elementId", element);
    assertThat(admin.post(Calls.SOURCES, body).status()).isEqualTo(status);
  }

  private UUID learn(UUID tenant, String lifecycle, int version) {
    UUID id = UUID.randomUUID();
    TenantContext.run(
        tenant,
        () ->
            sources.learn(
                List.of(new Element(id, "NR-AGG-03", "10.211.7.10", 830, lifecycle, version))));
    return id;
  }

  private static List<Element> elements(int count) {
    return IntStream.range(0, count)
        .mapToObj(
            number ->
                new Element(UUID.randomUUID(), "NR-" + number, "10.0.0.1", null, "installed", 1))
        .toList();
  }

  private static SourcePlan plan(String name, UUID profile) {
    return new SourcePlan(
        name,
        SourceChannel.SNMP_INFORM,
        profile,
        null,
        null,
        null,
        null,
        null,
        null,
        null,
        true,
        null);
  }

  private static String profileOf(Calls admin, String user) {
    return admin
        .made(Calls.PROFILES, with(profile("P " + UUID.randomUUID()), Map.of("userName", user)))
        .get("id")
        .asString();
  }

  private String binding(UUID tenant) {
    return TenantContext.call(
        tenant,
        () ->
            transactions.execute(
                begun ->
                    database.sql("select value from source_binding").query(String.class).single()));
  }
}
