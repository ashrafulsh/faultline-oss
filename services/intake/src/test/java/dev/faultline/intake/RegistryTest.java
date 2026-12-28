package dev.faultline.intake;

import static org.assertj.core.api.Assertions.assertThat;

import dev.faultline.intake.Calls.Answer;
import dev.faultline.intake.domain.TestAuthority;
import dev.faultline.platform.tenancy.Tenant;
import dev.faultline.platform.tenancy.TenantContext;
import dev.faultline.platform.tenancy.TenantDirectory;
import dev.faultline.platformtest.RoundTrips;
import dev.faultline.platformtest.TestIdentity;
import java.security.SecureRandom;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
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
@ContextConfiguration(initializers = IntakeServices.class)
@Import(RoundTrips.class)
abstract class RegistryTest {

  static final String AUTH = "invented-auth-phrase";
  static final String PRIVACY = "invented-privacy-phrase";
  static final String COMMUNITY = "invented-community";

  private static final SecureRandom RANDOM = new SecureRandom();

  @Autowired RestTestClient client;
  @Autowired TenantDirectory tenants;
  @Autowired RoundTrips trips;
  @Autowired JdbcClient database;
  @Autowired TransactionTemplate transactions;

  UUID operator(boolean allowsLegacy) {
    UUID id = UUID.randomUUID();
    tenants.learn(
        new Tenant(id, "t-" + id.toString().substring(0, 13), "Demo", "UTC", Tenant.Status.ACTIVE),
        "{\"allowLegacySnmp\":" + allowsLegacy + "}",
        1);
    return id;
  }

  Calls admin(UUID tenant) {
    return new Calls(client, TestIdentity.shared().staff(tenant, "tenant_admin"));
  }

  int rows(UUID tenant, String table) {
    return TenantContext.call(
        tenant,
        () ->
            transactions.execute(
                begun ->
                    database.sql("select count(*) from " + table).query(Integer.class).single()));
  }

  Calls platform() {
    return new Calls(client, TestIdentity.shared().withoutTenant("platform_admin"));
  }

  Answer setRanges(UUID tenant, List<String> ranges) {
    String path = Calls.RANGES + "/" + tenant;
    return platform().put(path, platform().get(path).tag(), Map.of("ranges", ranges));
  }

  static String block() {
    return "10.%d.%d.".formatted(RANDOM.nextInt(1, 200), RANDOM.nextInt(256));
  }

  static String engine() {
    byte[] rest = new byte[8];
    RANDOM.nextBytes(rest);
    return "80007ed905" + HexFormat.of().formatHex(rest);
  }

  static Map<String, Object> profile(String name) {
    return with(
        Map.of(
            "name",
            name,
            "userName",
            "nms",
            "authProtocol",
            "SHA_256",
            "privacyProtocol",
            "AES_128",
            "keyExtension",
            "STANDARD"),
        Map.of("authPassphrase", AUTH, "privacyPassphrase", PRIVACY));
  }

  static Map<String, Object> trap(String name, String profile, String engine) {
    return Map.of(
        "name",
        name,
        "channel",
        "SNMP_TRAP",
        "profileId",
        profile,
        "engineId",
        engine,
        "enabled",
        true);
  }

  static Map<String, Object> inform(String name, String profile) {
    return Map.of("name", name, "channel", "SNMP_INFORM", "profileId", profile, "enabled", true);
  }

  static Map<String, Object> v2c(String name, String address) {
    return Map.of(
        "name",
        name,
        "channel",
        "SNMP_TRAP",
        "v2cAddress",
        address,
        "v2cCommunity",
        COMMUNITY,
        "enabled",
        true);
  }

  static Map<String, Object> syslog(String name, String host, String address) {
    return Map.of(
        "name",
        name,
        "channel",
        "SYSLOG_UDP",
        "syslog",
        Map.of("host", host, "address", address),
        "enabled",
        true);
  }

  static Map<String, Object> tls(String name, String authority, String commonName) {
    return Map.of(
        "name",
        name,
        "channel",
        "SYSLOG_TLS",
        "tls",
        Map.of("authorityId", authority, "commonName", commonName),
        "enabled",
        true);
  }

  static JsonNode registered(Calls admin, TestAuthority authority) {
    return admin.made(
        Calls.AUTHORITIES,
        Map.of("name", "Devices " + UUID.randomUUID(), "certificate", authority.pem()));
  }

  static Answer prove(Calls admin, JsonNode registered, TestAuthority signer) {
    String code = registered.get("challenge").asString();
    return admin.post(
        Calls.AUTHORITIES + "/" + registered.get("id").asString() + "/verify",
        Map.of("certificate", signer.device(code).certificate()));
  }

  static JsonNode proven(Calls admin, TestAuthority authority) {
    Answer answer = prove(admin, registered(admin, authority), authority);
    assertThat(answer.status()).as(answer.body().toString()).isEqualTo(200);
    return answer.body();
  }

  static Map<String, Object> with(Map<String, Object> body, Map<String, Object> more) {
    Map<String, Object> all = new HashMap<>(body);
    all.putAll(more);
    return all;
  }

  static Map<String, Object> without(Map<String, Object> body, String... fields) {
    Map<String, Object> rest = new HashMap<>(body);
    List.of(fields).forEach(rest::remove);
    return rest;
  }

  static void refused(Answer answer, int status, String code) {
    assertThat(answer.status()).as(answer.body().toString()).isEqualTo(status);
    assertThat(answer.code()).isEqualTo(code);
  }

  static void refused(Answer answer, String code, String pointer) {
    refused(answer, 422, code);
    assertThat(answer.body().get("errors").findValuesAsString("pointer")).contains(pointer);
  }
}
