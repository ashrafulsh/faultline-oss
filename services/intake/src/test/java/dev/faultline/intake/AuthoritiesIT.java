package dev.faultline.intake;

import static org.assertj.core.api.Assertions.assertThat;

import dev.faultline.intake.Calls.Answer;
import dev.faultline.intake.application.Authorities;
import dev.faultline.intake.domain.Certificates;
import dev.faultline.intake.domain.TestAuthority;
import dev.faultline.platform.tenancy.TenantContext;
import dev.faultline.platformtest.TestIdentity;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.JsonNode;

class AuthoritiesIT extends RegistryTest {

  private static final String NAMES = "/api/intake/v1/source-authorities";

  @Autowired private Authorities authorities;

  @Test
  void f09T10_authorityWaitsForAProofThatItsOwnerAloneCanMake() {
    TestAuthority devices = TestAuthority.named("Veldmark devices");
    Calls ostrel = admin(operator(false));
    JsonNode claimed = registered(ostrel, devices);

    assertThat(claimed.get("state").asString()).isEqualTo("PENDING");
    assertThat(claimed.get("fingerprint").asString())
        .isEqualTo(Certificates.fingerprint(devices.read()));
    assertThat(claimed.get("subject").asString()).isEqualTo("CN=Veldmark devices");
    assertThat(claimed.get("challenge").asString()).matches("faultline-[0-9a-f]{32}");
    assertThat(Instant.parse(claimed.get("challengeUntil").asString()))
        .isEqualTo(Instant.parse(claimed.get("createdAt").asString()).plus(Duration.ofHours(24)));
    refused(
        prove(ostrel, claimed, TestAuthority.named("Veldmark devices")),
        "proof-refused",
        "/certificate");
    assertThat(list(ostrel).getFirst().get("state").asString()).isEqualTo("PENDING");
    assertThat(ostrel.get(NAMES).body().get("items")).isEmpty();
    refused(
        ostrel.post(Calls.SOURCES, tls("OS-1", id(claimed), "nr-1")),
        "unknown-authority",
        "/tls/authorityId");

    Calls veldmark = admin(operator(false));
    JsonNode ours = proven(veldmark, devices);
    assertThat(ours.get("state").asString()).isEqualTo("VERIFIED");
    assertThat(ours.get("version").asInt()).isEqualTo(2);
    assertThat(veldmark.get(NAMES).body().get("items").findValuesAsString("id"))
        .containsExactly(id(ours));
    refused(prove(ostrel, claimed, devices), 409, "authority-taken");
    refused(prove(veldmark, ours, devices), 409, "authority-proven");
    assertThat(veldmark.get("/api/intake/v1/audit-events?objectId=" + id(ours)).body().get("items"))
        .extracting(entry -> entry.get("action").asString())
        .containsExactly("tenant-authority.proven", "tenant-authority.registered");
  }

  @Test
  void proofNeedsTheCodeAndComesWithinADay() {
    TestAuthority devices = TestAuthority.named("Devices");
    UUID tenant = operator(false);
    Calls admin = admin(tenant);
    JsonNode claimed = registered(admin, devices);
    String verify = Calls.AUTHORITIES + "/" + id(claimed) + "/verify";

    refused(
        admin.post(verify, Map.of("certificate", devices.device("nr-1").certificate())),
        "proof-refused",
        "/certificate");
    refused(
        admin.post(verify, Map.of("certificate", devices.pem())), "proof-refused", "/certificate");
    refused(admin.post(verify, Map.of("certificate", "x")), "validation", "/certificate");
    refused(admin.post(verify, Map.of()), "validation", "/certificate");
    refused(
        admin(operator(false)).post(verify, Map.of("certificate", devices.pem())),
        404,
        "authority-not-found");

    age(tenant, "interval '24 hours 1 second'");
    refused(prove(admin, claimed, devices), 409, "proof-too-late");
    age(tenant, "interval '-1 hour'");
    assertThat(prove(admin, claimed, devices).status()).isEqualTo(200);
  }

  @Test
  void onlyACertificateOfAGoodAuthorityIsRegisteredAndEachOnce() {
    Calls admin = admin(operator(false));
    TestAuthority devices = TestAuthority.named("Devices");
    Map<String, Object> wanted = Map.of("name", "Devices", "certificate", devices.pem());

    for (String wrong :
        List.of("", devices.pem() + devices.key(), devices.device("nr-1").certificate())) {
      refused(
          admin.post(Calls.AUTHORITIES, with(wanted, Map.of("certificate", wrong))),
          "validation",
          "/certificate");
    }
    refused(
        admin.post(Calls.AUTHORITIES, with(wanted, Map.of("name", " "))), "validation", "/name");
    admin.made(Calls.AUTHORITIES, wanted);
    refused(
        admin.post(
            Calls.AUTHORITIES, with(wanted, Map.of("certificate", TestAuthority.named("x").pem()))),
        409,
        "name-taken");
    refused(
        admin.post(
            Calls.AUTHORITIES, Map.of("name", "Again", "certificate", devices.renewed("Devices"))),
        409,
        "authority-registered");
    IntStream.range(0, 4).forEach(number -> registered(admin, TestAuthority.named("x")));
    refused(
        admin.post(
            Calls.AUTHORITIES,
            Map.of("name", "Sixth", "certificate", TestAuthority.named("x").pem())),
        409,
        "too-many-authorities");
    assertThat(list(admin)).hasSize(5);
  }

  @Test
  void sourceNeedsItsProvenAuthorityAndANameThatIsFree() {
    TestAuthority devices = TestAuthority.named("Devices");
    UUID tenant = operator(false);
    Calls admin = admin(tenant);
    JsonNode authority = proven(admin, devices);
    Map<String, Object> wanted = tls("NR-1", id(authority), "nr-1.example");

    JsonNode made = admin.made(Calls.SOURCES, wanted);

    assertThat(made.get("trust").asString()).isEqualTo("HIGH");
    assertThat(made.get("syslog").isNull()).isTrue();
    assertThat(made.get("tls"))
        .isEqualTo(
            Calls.JSON.valueToTree(
                Map.of("authorityId", id(authority), "commonName", "nr-1.example", "zone", "UTC")));
    assertThat(list(admin).getFirst().get("sources").asInt()).isEqualTo(1);
    refused(
        admin.post(Calls.SOURCES, tls("NR-2", id(authority), "nr-1.example")),
        409,
        "binding-taken");
    admin.made(Calls.SOURCES, tls("NR-2", id(authority), "NR-1.example"));
    refused(
        admin.post(Calls.SOURCES, tls("NR-3", UUID.randomUUID().toString(), "nr-3")),
        "unknown-authority",
        "/tls/authorityId");
    refused(
        admin(operator(false)).post(Calls.SOURCES, tls("OS-1", id(authority), "nr-1.example")),
        "unknown-authority",
        "/tls/authorityId");

    String path = Calls.SOURCES + "/" + id(made);
    Map<String, Object> lisbon =
        with(
            wanted,
            Map.of(
                "tls",
                Map.of(
                    "authorityId", id(authority), "commonName", "nr-9", "zone", "Europe/Lisbon")));
    Answer changed = admin.put(path, "\"1\"", lisbon);
    assertThat(changed.status()).as(changed.body().toString()).isEqualTo(200);
    assertThat(admin.get(path).body().get("tls").get("commonName").asString()).isEqualTo("nr-9");
    assertThat(admin.get(path).body().get("tls").get("zone").asString()).isEqualTo("Europe/Lisbon");
    assertThat(admin.get("/api/intake/v1/audit-events?objectId=" + id(made)).body().toString())
        .contains("nr-9");

    remove(admin, authority);
    assertThat(list(admin)).isEmpty();
    refused(admin.put(path, "\"2\"", lisbon), "unknown-authority", "/tls/authorityId");
    assertThat(admin.put(path, "\"2\"", with(lisbon, Map.of("enabled", false))).status())
        .isEqualTo(200);
    assertThat(rows(tenant, "tenant_ca")).isEqualTo(1);

    JsonNode again = proven(admin, devices);
    assertThat(
            admin
                .put(
                    path,
                    "\"3\"",
                    with(lisbon, Map.of("tls", tls("x", id(again), "nr-9").get("tls"))))
                .status())
        .isEqualTo(200);
  }

  @Test
  void authorityLeavesOnTheStateThatWasSeen() {
    UUID tenant = operator(false);
    Calls admin = admin(tenant);
    JsonNode claimed = registered(admin, TestAuthority.named("Devices"));
    String path = Calls.AUTHORITIES + "/" + id(claimed);

    refused(admin.delete(path, "\"2\""), 412, "changed-meanwhile");
    refused(admin.delete(path, null), 428, "if-match-missing");
    refused(admin(operator(false)).delete(path, "\"1\""), 404, "authority-not-found");
    remove(admin, claimed);
    refused(admin.delete(path, "\"1\""), 404, "authority-not-found");
    assertThat(rows(tenant, "tenant_ca")).isZero();
  }

  @Test
  void engineerSeesOnlyTheNamesOfAuthorities() {
    UUID tenant = operator(false);
    proven(admin(tenant), TestAuthority.named("Devices"));
    Calls engineer = new Calls(client, TestIdentity.shared().staff(tenant, "network_engineer"));

    refused(engineer.get(Calls.AUTHORITIES), 403, "permission-denied");
    JsonNode names = engineer.get(NAMES).body().get("items");
    assertThat(names).hasSize(1);
    assertThat(names.get(0).propertyNames()).containsExactlyInAnyOrder("id", "name");
  }

  @Test
  void oneAndFiveAuthoritiesTakeTheSameNumberOfRoundTrips() {
    UUID tenant = operator(false);
    Calls admin = admin(tenant);
    registered(admin, TestAuthority.named("x"));
    List<String> one =
        TenantContext.call(
            tenant, () -> trips.during(() -> assertThat(authorities.all()).hasSize(1)));
    IntStream.range(0, 4).forEach(number -> registered(admin, TestAuthority.named("x")));

    List<String> many =
        TenantContext.call(
            tenant, () -> trips.during(() -> assertThat(authorities.all()).hasSize(5)));

    assertThat(many).isEqualTo(one).hasSize(1);
  }

  private void age(UUID tenant, String interval) {
    TenantContext.run(
        tenant,
        () ->
            transactions.executeWithoutResult(
                begun ->
                    database
                        .sql("update tenant_ca set created_at = now() - " + interval)
                        .update()));
  }

  private static void remove(Calls admin, JsonNode authority) {
    Answer removed =
        admin.delete(
            Calls.AUTHORITIES + "/" + id(authority),
            "\"" + authority.get("version").asInt() + "\"");
    assertThat(removed.status()).as(removed.body().toString()).isEqualTo(204);
  }

  private static List<JsonNode> list(Calls admin) {
    return admin.get(Calls.AUTHORITIES).body().get("items").valueStream().toList();
  }

  private static String id(JsonNode made) {
    return made.get("id").asString();
  }
}
