package dev.faultline.intake;

import static org.assertj.core.api.Assertions.assertThat;

import dev.faultline.intake.Calls.Answer;
import dev.faultline.intake.application.Position;
import dev.faultline.intake.application.Profiles;
import dev.faultline.intake.domain.AuthProtocol;
import dev.faultline.intake.domain.KeyExtension;
import dev.faultline.intake.domain.Login;
import dev.faultline.intake.domain.Passphrases;
import dev.faultline.intake.domain.PrivacyProtocol;
import dev.faultline.platform.tenancy.TenantContext;
import dev.faultline.platform.vault.FieldCipher;
import dev.faultline.platform.vault.FieldCipher.Place;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;

@ExtendWith(OutputCaptureExtension.class)
class ProfilesIT extends RegistryTest {

  @Autowired private Profiles profiles;
  @Autowired private FieldCipher vault;
  @Autowired private JdbcClient database;
  @Autowired private TransactionTemplate transactions;

  @Test
  void f08T10_passphrasesComeBackNowhere(CapturedOutput output) {
    UUID tenant = operator(false);
    Calls admin = admin(tenant);
    Answer made = admin.post(Calls.PROFILES, profile("Core routers"));
    assertThat(made.status()).as(made.body().toString()).isEqualTo(201);
    assertThat(made.tag()).isEqualTo("\"1\"");
    String id = made.body().get("id").asString();
    String path = Calls.PROFILES + "/" + id;

    Answer changed = admin.put(path, "\"1\"", profile("Edge routers"));
    Answer read = admin.get(path);
    Answer list = admin.get(Calls.PROFILES);
    Answer refused =
        admin.post(
            Calls.PROFILES, with(profile("Two equal ones"), Map.of("privacyPassphrase", AUTH)));
    Answer audit = admin.get("/api/intake/v1/audit-events?objectId=" + id);

    refused(refused, "validation", "/privacyPassphrase");
    assertThat(changed.body()).isEqualTo(read.body());
    assertThat(List.of(made, changed, read, list, refused, audit))
        .allSatisfy(
            answer -> assertThat(answer.body().toString()).doesNotContain(AUTH, PRIVACY, "v1:"));
    assertThat(audit.body().get("items").findValuesAsString("action"))
        .containsExactly("credential-profile.changed", "credential-profile.created");
    JsonNode after = audit.body().get("items").get(0).get("after");
    assertThat(after.toString()).contains("\"rekeyed\":true").contains("Edge routers");
    assertThat(stored(tenant)).hasSize(1).allSatisfy(row -> assertThat(row).startsWith("v1:"));
    assertThat(output.getAll()).doesNotContain(AUTH, PRIVACY);
  }

  @Test
  void sameKeyWithOtherPassphrasesIsNoRepeatAndTheKeptTraceIsNoGuessingList() {
    UUID tenant = operator(false);
    Calls admin = admin(tenant);
    Map<String, String> key = Map.of("Idempotency-Key", UUID.randomUUID().toString());
    Map<String, Object> body = profile("Core routers");

    Answer first = admin.call(HttpMethod.POST, Calls.PROFILES, body, key);
    Answer again = admin.call(HttpMethod.POST, Calls.PROFILES, body, key);
    Answer other =
        admin.call(
            HttpMethod.POST,
            Calls.PROFILES,
            with(body, Map.of("authPassphrase", "another-one")),
            key);

    assertThat(first.status()).isEqualTo(201);
    assertThat(again.body()).isEqualTo(first.body());
    assertThat(other.status()).isEqualTo(422);
    assertThat(admin.get(Calls.PROFILES).body().get("items")).hasSize(1);
  }

  @Test
  void onlyTheNameOfAUsedProfileCanChange() {
    Calls admin = admin(operator(false));
    String id = admin.made(Calls.PROFILES, profile("Core routers")).get("id").asString();
    String path = Calls.PROFILES + "/" + id;
    assertThat(admin.get(path).body().get("inUse").asBoolean()).isFalse();
    String source = admin.made(Calls.SOURCES, trap("NR-AGG-03", id, engine())).get("id").asString();

    refused(admin.put(path, "\"1\"", profile("Core routers")), 409, "in-use");
    refused(
        admin.put(
            path,
            "\"1\"",
            with(
                without(profile("Core routers"), "authPassphrase", "privacyPassphrase"),
                Map.of("userName", "other"))),
        409,
        "in-use");
    refused(admin.delete(path, "\"1\""), 409, "in-use");
    Answer renamed =
        admin.put(
            path, "\"1\"", without(profile("Edge routers"), "authPassphrase", "privacyPassphrase"));
    assertThat(renamed.status()).isEqualTo(200);
    assertThat(renamed.tag()).isEqualTo("\"2\"");
    assertThat(renamed.body().get("inUse").asBoolean()).isTrue();

    assertThat(admin.delete(Calls.SOURCES + "/" + source, "\"1\"").status()).isEqualTo(204);
    refused(admin.delete(path, "\"1\""), 412, "changed-meanwhile");
    assertThat(admin.delete(path, "\"2\"").status()).isEqualTo(204);
    refused(admin.get(path), 404, "profile-not-found");
  }

  @Test
  void oldPassphrasesStayWhenNoneAreGivenAndNothingChangesWithoutAChange() {
    UUID tenant = operator(false);
    Calls admin = admin(tenant);
    String path =
        Calls.PROFILES
            + "/"
            + admin.made(Calls.PROFILES, profile("Core routers")).get("id").asString();
    List<String> before = stored(tenant);

    Answer same =
        admin.put(
            path, "\"1\"", without(profile("Core routers"), "authPassphrase", "privacyPassphrase"));
    Answer other =
        admin.put(
            path, "\"1\"", without(profile("Edge routers"), "authPassphrase", "privacyPassphrase"));

    assertThat(same.tag()).isEqualTo("\"1\"");
    assertThat(other.tag()).isEqualTo("\"2\"");
    assertThat(stored(tenant)).isEqualTo(before);
    refused(
        admin.put(path, "\"2\"", without(profile("Edge routers"), "privacyPassphrase")),
        "validation",
        "/privacyPassphrase");
    refused(admin.put(path, null, profile("Edge routers")), 428, "if-match-missing");
  }

  @Test
  void newPassphrasesReplaceTheOldOnesEachInItsPlace() {
    UUID tenant = operator(false);
    Calls admin = admin(tenant);
    UUID id =
        UUID.fromString(admin.made(Calls.PROFILES, profile("Core routers")).get("id").asString());
    assertThat(readable(tenant, id)).containsExactly(AUTH, PRIVACY);

    Answer changed =
        admin.put(
            Calls.PROFILES + "/" + id,
            "\"1\"",
            with(
                profile("Core routers"),
                Map.of("authPassphrase", "other-auth", "privacyPassphrase", "other-privacy")));

    assertThat(changed.status()).as(changed.body().toString()).isEqualTo(200);
    assertThat(readable(tenant, id)).containsExactly("other-auth", "other-privacy");
  }

  private List<String> readable(UUID tenant, UUID id) {
    return Stream.of("auth_secret_enc", "priv_secret_enc")
        .map(
            column ->
                new String(
                    vault.decrypt(
                        column(tenant, column).getFirst(),
                        new Place(tenant, "credential_profile", column, id)),
                    StandardCharsets.UTF_8))
        .toList();
  }

  @Test
  void sha1NeedsTheSettingForOldDevices() {
    Map<String, Object> old = with(profile("Old"), Map.of("authProtocol", "SHA_1"));

    refused(admin(operator(false)).post(Calls.PROFILES, old), "legacy-snmp-off", "/authProtocol");

    assertThat(admin(operator(true)).post(Calls.PROFILES, old).status()).isEqualTo(201);
  }

  @Test
  void nameIsTakenOnceForEachOperatorAndNobodySeesTheProfilesOfAnother() {
    Calls one = admin(operator(false));
    Calls other = admin(operator(false));
    String id = one.made(Calls.PROFILES, profile("Core routers")).get("id").asString();

    refused(one.post(Calls.PROFILES, profile("Core routers")), 409, "name-taken");
    assertThat(other.get(Calls.PROFILES).body().get("items")).isEmpty();
    refused(other.get(Calls.PROFILES + "/" + id), 404, "profile-not-found");
    refused(other.delete(Calls.PROFILES + "/" + id, "\"1\""), 404, "profile-not-found");
    refused(other.post(Calls.SOURCES, inform("NR-AGG-03", id)), "unknown-profile", "/profileId");
    assertThat(other.post(Calls.PROFILES, profile("Core routers")).status()).isEqualTo(201);
  }

  @Test
  void f08_oneAndFiftyProfilesNeedTheSameRoundTrips() {
    UUID tenant = operator(false);
    TenantContext.run(
        tenant,
        () -> {
          IntStream.range(0, 50)
              .forEach(
                  number ->
                      profiles.create(
                          new Login(
                              "Profile %02d".formatted(number),
                              "nms",
                              AuthProtocol.SHA_256,
                              PrivacyProtocol.AES_128,
                              KeyExtension.STANDARD),
                          new Passphrases(AUTH, PRIVACY)));

          List<String> one = trips.during(() -> profiles.page(Position.START, 1));
          List<String> many =
              trips.during(() -> assertThat(profiles.page(Position.START, 50)).hasSize(50));

          assertThat(many).isEqualTo(one).hasSize(1);
        });
  }

  @Test
  void pagesFollowEachOther() {
    Calls admin = admin(operator(false));
    List.of("b", "c", "a").forEach(name -> admin.made(Calls.PROFILES, profile(name)));

    JsonNode first = admin.get(Calls.PROFILES + "?limit=2").body();
    JsonNode second =
        admin.get(Calls.PROFILES + "?limit=2&cursor=" + first.get("nextCursor").asString()).body();

    assertThat(first.get("items").findValuesAsString("name")).containsExactly("a", "b");
    assertThat(second.get("items").findValuesAsString("name")).containsExactly("c");
    assertThat(second.path("nextCursor").isNull() || second.path("nextCursor").isMissingNode())
        .isTrue();
    refused(admin.get(Calls.PROFILES + "?cursor=QUJD"), "validation", "/cursor");
  }

  private List<String> stored(UUID tenant) {
    return column(tenant, "auth_secret_enc || priv_secret_enc");
  }

  private List<String> column(UUID tenant, String column) {
    return TenantContext.call(
        tenant,
        () ->
            transactions.execute(
                begun ->
                    database
                        .sql("select " + column + " from credential_profile")
                        .query(String.class)
                        .list()));
  }
}
