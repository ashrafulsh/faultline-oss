package dev.faultline.intake;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.awaitility.Awaitility.await;

import dev.faultline.intake.Calls.Answer;
import dev.faultline.intake.NetSnmp.Informer;
import dev.faultline.intake.NetSnmp.Signer;
import dev.faultline.intake.application.OverdueRotations;
import dev.faultline.intake.application.Profiles;
import dev.faultline.intake.application.Rotations;
import dev.faultline.intake.domain.Binding.Generation;
import dev.faultline.intake.domain.Passphrases;
import dev.faultline.platform.tenancy.TenantContext;
import dev.faultline.platform.vault.FieldCipher;
import dev.faultline.platform.vault.FieldCipher.Place;
import dev.faultline.platform.vault.VaultColumns;
import dev.faultline.platform.vault.VaultColumns.Column;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import tools.jackson.databind.JsonNode;

@ExtendWith(OutputCaptureExtension.class)
class RotationIT extends ListenerTest {

  private static final String NEXT_AUTH = "invented-next-auth-phrase";
  private static final String NEXT_PRIVACY = "invented-next-privacy-phrase";
  private static final Map<String, Object> NEXT =
      Map.of(
          "userName", "nms-2027", "authPassphrase", NEXT_AUTH, "privacyPassphrase", NEXT_PRIVACY);

  @Autowired private FieldCipher vault;
  @Autowired private OverdueRotations overdue;
  @Autowired private Rotations rotations;
  @Autowired private VaultColumns columns;
  @Autowired private Profiles profiles;

  private record Operator(UUID tenant, Calls admin, String profile) {

    String path() {
      return Calls.PROFILES + "/" + profile;
    }

    JsonNode source(Map<String, Object> wanted) {
      return admin.made(Calls.SOURCES, wanted);
    }

    void starts() {
      admin.made(path() + "/rotation", NEXT);
    }

    Answer ends(String choice) {
      return admin.delete(path() + "/rotation" + choice, admin.get(path()).tag());
    }

    JsonNode rotation() {
      return admin.get(path()).body().path("rotation");
    }

    JsonNode users(String source) {
      return admin.get(Calls.SOURCES + "/" + source).body().get("users");
    }

    String nextUser(String source) {
      return users(source)
          .valueStream()
          .filter(user -> user.get("generation").asString().equals("NEXT"))
          .findFirst()
          .orElseThrow()
          .get("userName")
          .asString();
    }
  }

  private Operator operatorWithProfile() {
    UUID tenant = operator(false);
    Calls admin = admin(tenant);
    return new Operator(
        tenant, admin, admin.made(Calls.PROFILES, profile("Core routers")).get("id").asString());
  }

  private static Signer next(String engine) {
    return new Signer(engine, "nms-2027", "SHA-256", NEXT_AUTH, "AES", NEXT_PRIVACY);
  }

  private boolean isAnswered(Informer informer) throws Exception {
    return informer.isAnswered(listener.port(), 5, 2);
  }

  private void arrivedFrom(String source) throws Exception {
    assertThat(records.of(source).poll(20, TimeUnit.SECONDS)).isNotNull();
    records.of(source).clear();
  }

  private void isSeenWithTheNextUser(Operator operator, int devices) {
    await()
        .atMost(Duration.ofSeconds(20))
        .untilAsserted(
            () -> assertThat(operator.rotation().get("seenSources").asInt()).isEqualTo(devices));
  }

  @Test
  void f08T15_nothingIsLostWhileTheLoginChangesAndTheOldUsersEndWithIt() throws Exception {
    Operator operator = operatorWithProfile();
    String engine = engine();
    String traps =
        operator.source(trap("NR-AGG-03", operator.profile(), engine)).get("id").asString();
    JsonNode informing = operator.source(inform("NR-AGG-04", operator.profile()));
    String informs = informing.get("id").asString();
    Informer old = new Informer(informing.get("informUser").asString());
    arrives(traps, Signer.standard(engine).linkDown(1, 1_000));
    assertThat(isAnswered(old)).isTrue();
    arrivedFrom(informs);

    operator.starts();

    assertThat(operator.users(traps).valueStream())
        .extracting(
            user -> user.get("generation").asString(), user -> user.get("userName").asString())
        .containsExactly(tuple("CURRENT", "nms"), tuple("NEXT", "nms-2027"));
    Informer next = new Informer(operator.nextUser(informs), NEXT_AUTH, NEXT_PRIVACY);
    assertThat(next.user()).matches("fl[a-z0-9]{10}").isNotEqualTo(old.user());
    assertThat(operator.rotation().get("sources").asInt()).isEqualTo(2);
    assertThat(operator.rotation().get("seenSources").asInt()).isZero();

    arrives(traps, Signer.standard(engine).linkDown(1, 1_010));
    arrives(traps, next(engine).linkDown(1, 1_020));
    arrives(traps, Signer.standard(engine).linkDown(1, 1_030));
    assertThat(isAnswered(old)).isTrue();
    arrivedFrom(informs);
    arrives(traps, next(engine).linkDown(1, 1_035));
    Answer asked = operator.ends("");
    refused(asked, 409, "devices-locked-out");
    assertThat(asked.body().get("detail").asString())
        .contains("1 of 2", "NR-AGG-04")
        .doesNotContain("NR-AGG-03");

    assertThat(isAnswered(next)).isTrue();
    arrivedFrom(informs);
    assertThat(isAnswered(old)).isTrue();
    arrivedFrom(informs);
    refused(operator.ends(""), 409, "devices-locked-out");
    assertThat(isAnswered(next)).isTrue();
    arrivedFrom(informs);
    assertThat(operator.rotation().get("seenSources").asInt()).isEqualTo(2);
    assertThat(operator.ends("").status()).isEqualTo(204);

    JsonNode after = operator.admin().get(operator.path()).body();
    assertThat(after.get("userName").asString()).isEqualTo("nms-2027");
    assertThat(after.path("rotation").isMissingNode() || after.get("rotation").isNull()).isTrue();
    assertThat(rows(operator.tenant(), "engine_key")).isEqualTo(2);
    isSoonRejected("unknown_user", traps, Signer.standard(engine).linkDown(1, 1_040));
    arrives(traps, next(engine).linkDown(1, 1_050));
    assertThat(old.isAnswered(listener.port(), 0, 2)).isFalse();
    assertThat(isAnswered(next)).isTrue();
    arrivedFrom(informs);
    assertThat(operator.users(informs).valueStream())
        .extracting(
            user -> user.get("generation").asString(), user -> user.get("userName").asString())
        .containsExactly(tuple("CURRENT", next.user()));
    assertThat(
            operator.admin().get(Calls.SOURCES + "/" + informs).body().get("informUser").asString())
        .isEqualTo(next.user());
  }

  @Test
  void aRotationCanBeGivenUpAndAsksBeforeItLocksOutAChangedDevice() throws Exception {
    Operator operator = operatorWithProfile();
    String engine = engine();
    String source =
        operator.source(trap("NR-AGG-03", operator.profile(), engine)).get("id").asString();
    operator.starts();
    arrives(source, next(engine).linkDown(1, 1_000));

    refused(operator.ends("?keep=CURRENT"), 409, "devices-locked-out");
    assertThat(operator.ends("?keep=CURRENT&lockOut=true").status()).isEqualTo(204);

    isSoonRejected("unknown_user", source, next(engine).linkDown(1, 1_010));
    arrives(source, Signer.standard(engine).linkDown(1, 1_020));
    assertThat(operator.admin().get(operator.path()).body().get("userName").asString())
        .isEqualTo("nms");
    assertThat(operator.users(source)).hasSize(1);
    assertThat(rows(operator.tenant(), "engine_key")).isEqualTo(1);
    assertThat(rows(operator.tenant(), "credential_profile where next_until is null")).isEqualTo(1);
    refused(operator.ends("?keep=CURRENT"), 409, "no-rotation");
  }

  @Test
  void aSilentDeviceIsLockedOutOnlyWhenAPersonSaysSo() {
    Operator operator = operatorWithProfile();
    operator.source(trap("NR-AGG-03", operator.profile(), engine()));
    operator.starts();

    refused(operator.ends("?keep=NEXT"), 409, "devices-locked-out");
    assertThat(operator.ends("?keep=NEXT&lockOut=true").status()).isEqualTo(204);

    assertThat(
            operator
                .admin()
                .get("/api/intake/v1/audit-events?objectId=" + operator.profile())
                .body()
                .get("items")
                .valueStream())
        .extracting(entry -> entry.get("action").asString())
        .containsExactly(
            "credential-profile.rotation-ended",
            "credential-profile.rotation-started",
            "credential-profile.created");
  }

  @Test
  void nextPassphrasesTakeThePlaceOfTheOldOnesAndComeBackNowhere(CapturedOutput output) {
    Operator operator = operatorWithProfile();
    operator.source(trap("NR-AGG-03", operator.profile(), engine()));

    Answer started = operator.admin().post(operator.path() + "/rotation", NEXT);

    assertThat(started.status()).isEqualTo(201);
    assertThat(started.tag()).isEqualTo("\"2\"");
    assertThat(readable(operator, "next_auth_secret_enc", "next_priv_secret_enc"))
        .containsExactly(NEXT_AUTH, NEXT_PRIVACY);
    assertThat(readable(operator, "auth_secret_enc", "priv_secret_enc"))
        .containsExactly(AUTH, PRIVACY);
    assertThat(operator.ends("?lockOut=true").status()).isEqualTo(204);
    assertThat(readable(operator, "auth_secret_enc", "priv_secret_enc"))
        .containsExactly(NEXT_AUTH, NEXT_PRIVACY);
    Answer audit =
        operator.admin().get("/api/intake/v1/audit-events?objectId=" + operator.profile());
    assertThat(List.of(started, operator.admin().get(Calls.PROFILES), audit))
        .allSatisfy(
            answer ->
                assertThat(answer.body().toString())
                    .doesNotContain(NEXT_AUTH, NEXT_PRIVACY, "v1:"));
    assertThat(output.getAll()).doesNotContain(NEXT_AUTH, NEXT_PRIVACY);
  }

  @Test
  void everyEncryptedColumnIsWrittenAgainWithANewKey() {
    List<Column> stored =
        database
            .sql(
                """
                select table_name, column_name from information_schema.columns
                 where column_name like '%\\_enc'
                """)
            .query((row, number) -> new Column(row.getString(1), row.getString(2)))
            .list();

    assertThat(columns.columns()).containsExactlyInAnyOrderElementsOf(stored);
  }

  private List<String> readable(Operator operator, String... columns) {
    return Stream.of(columns)
        .map(
            column ->
                new String(
                    vault.decrypt(
                        TenantContext.call(
                            operator.tenant(),
                            () ->
                                transactions.execute(
                                    begun ->
                                        database
                                            .sql("select " + column + " from credential_profile")
                                            .query(String.class)
                                            .single())),
                        new Place(
                            operator.tenant(),
                            "credential_profile",
                            column,
                            UUID.fromString(operator.profile()))),
                    StandardCharsets.UTF_8))
        .toList();
  }

  @Test
  void aRotationNeedsANewUserAndGoodPassphrasesAndRunsOnce() {
    Operator operator = operatorWithProfile();
    operator.source(trap("NR-AGG-03", operator.profile(), engine()));
    String path = operator.path() + "/rotation";

    refused(
        operator.admin().post(path, with(NEXT, Map.of("userName", "nms"))),
        "validation",
        "/userName");
    refused(
        operator.admin().post(path, with(NEXT, Map.of("privacyPassphrase", NEXT_AUTH))),
        "validation",
        "/privacyPassphrase");
    refused(admin(operator(false)).post(path, NEXT), 404, "profile-not-found");
    operator.starts();
    refused(operator.admin().post(path, NEXT), 409, "rotation-running");
    refused(operator.admin().delete(path, "\"1\""), 412, "changed-meanwhile");
    refused(operator.admin().delete(path, null), 428, "if-match-missing");
    refused(admin(operator(false)).delete(path, "\"2\""), 404, "profile-not-found");
  }

  @Test
  void aProfileNobodyUsesKeepsItsLoginWhileARotationRuns() {
    Operator operator = operatorWithProfile();
    operator.starts();

    refused(
        operator.admin().put(operator.path(), "\"2\"", profile("Core routers")),
        409,
        "rotation-running");
    assertThat(
            operator
                .admin()
                .put(
                    operator.path(),
                    "\"2\"",
                    without(profile("Edge routers"), "authPassphrase", "privacyPassphrase"))
                .status())
        .isEqualTo(200);
    assertThat(operator.rotation().get("userName").asString()).isEqualTo("nms-2027");
  }

  @Test
  void aSourceThatComesOrMovesWhileALoginChangesHasTheUsersOfItsProfile() throws Exception {
    Operator operator = operatorWithProfile();
    Calls admin = operator.admin();
    String other = admin.made(Calls.PROFILES, profile("Edge routers")).get("id").asString();
    String mover = admin.made(Calls.SOURCES, inform("NR-AGG-05", other)).get("id").asString();
    operator.starts();
    String engine = engine();
    String late =
        operator.source(trap("NR-AGG-03", operator.profile(), engine)).get("id").asString();
    arrives(late, Signer.standard(engine).linkDown(1, 1_000));
    arrives(late, next(engine).linkDown(1, 1_010));
    isSeenWithTheNextUser(operator, 1);

    String path = Calls.SOURCES + "/" + late;
    Map<String, Object> renamed = trap("NR-AGG-33", operator.profile(), engine);
    assertThat(admin.put(path, "\"1\"", renamed).status()).isEqualTo(200);
    assertThat(operator.rotation().get("seenSources").asInt()).isEqualTo(1);

    String moverPath = Calls.SOURCES + "/" + mover;
    admin.put(moverPath, "\"1\"", inform("NR-AGG-05", operator.profile()));
    String first = operator.nextUser(mover);
    assertThat(operator.rotation().get("sources").asInt()).isEqualTo(2);
    admin.put(moverPath, "\"2\"", inform("NR-AGG-05", other));
    assertThat(operator.users(mover)).hasSize(1);
    assertThat(operator.rotation().get("sources").asInt()).isEqualTo(1);
    admin.put(moverPath, "\"3\"", inform("NR-AGG-05", operator.profile()));
    String second = operator.nextUser(mover);
    assertThat(second).isNotEqualTo(first);
    admin.made(Calls.PROFILES + "/" + other + "/rotation", NEXT);
    admin.put(moverPath, "\"4\"", inform("NR-AGG-05", other));
    assertThat(operator.nextUser(mover)).isNotEqualTo(second);
  }

  @Test
  void aRotationThatRunsForMoreThanFourteenDaysNamesItsSilentDevices(CapturedOutput output)
      throws Exception {
    Operator operator = operatorWithProfile();
    String engine = engine();
    String seen =
        operator.source(trap("NR-AGG-03", operator.profile(), engine)).get("id").asString();
    operator.source(inform("NR-AGG-04", operator.profile()));
    operator.starts();
    assertThat(Instant.parse(operator.rotation().get("until").asString()))
        .isBetween(
            Instant.now().plus(Duration.ofDays(14)).minusSeconds(60),
            Instant.now().plus(Duration.ofDays(14)));
    arrives(seen, next(engine).linkDown(1, 1_000));
    isSeenWithTheNextUser(operator, 1);
    overdue.look();
    assertThat(output.getAll()).doesNotContain(operator.profile());

    TenantContext.run(
        operator.tenant(),
        () ->
            transactions.executeWithoutResult(
                begun ->
                    database
                        .sql("update credential_profile set next_until = now() - interval '1 hour'")
                        .update()));
    overdue.look();

    assertThat(metrics.get("faultline.intake.rotations.overdue").gauge().value()).isEqualTo(1);
    assertThat(output.getAll().lines().filter(line -> line.contains(operator.profile())))
        .hasSize(1)
        .allSatisfy(line -> assertThat(line).contains("NR-AGG-04").doesNotContain("NR-AGG-03"));
    arrives(seen, Signer.standard(engine).linkDown(1, 1_010));
    arrives(seen, next(engine).linkDown(1, 1_020));
    assertThat(operator.ends("?lockOut=true").status()).isEqualTo(204);
    overdue.look();
    assertThat(metrics.get("faultline.intake.rotations.overdue").gauge().value()).isZero();
  }

  @Test
  void aLoginOfMoreThanTenThousandSourcesIsNotChangedHalfway() {
    Operator operator = operatorWithProfile();
    TenantContext.run(
        operator.tenant(),
        () ->
            transactions.executeWithoutResult(
                begun ->
                    database
                        .sql(
                            """
                            insert into event_source
                              (id, tenant_id, name, channel, profile_id, trust, enabled, version,
                               created_at, updated_at)
                            select gen_random_uuid(), ?, 'S-' || number, 'SNMP_TRAP', ?, 'HIGH',
                                   false, 1, now(), now()
                              from generate_series(1, 10001) as number
                            """)
                        .params(operator.tenant(), UUID.fromString(operator.profile()))
                        .update()));

    refused(operator.admin().post(operator.path() + "/rotation", NEXT), 409, "too-many-sources");

    assertThat(rows(operator.tenant(), "credential_profile where next_until is null")).isEqualTo(1);
  }

  @Test
  void oneAndFiftySourcesNeedTheSameRoundTrips() {
    List<List<String>> starts = new ArrayList<>();
    List<List<String>> reads = new ArrayList<>();
    List<List<String>> ends = new ArrayList<>();
    for (int count : List.of(1, 50)) {
      Operator operator = operatorWithProfile();
      IntStream.range(0, count)
          .forEach(
              number ->
                  operator.source(
                      number % 2 == 0
                          ? trap("S-" + number, operator.profile(), engine())
                          : inform("S-" + number, operator.profile())));
      UUID profile = UUID.fromString(operator.profile());
      TenantContext.run(
          operator.tenant(),
          () -> {
            starts.add(
                trips.during(
                    () ->
                        rotations.start(
                            profile, "nms-2027", new Passphrases(NEXT_AUTH, NEXT_PRIVACY))));
            reads.add(trips.during(() -> profiles.get(profile)));
            ends.add(trips.during(() -> rotations.end(profile, 2, Generation.NEXT, true)));
          });
    }
    assertThat(List.of(starts, reads, ends))
        .allSatisfy(two -> assertThat(two.get(1)).hasSameSizeAs(two.get(0)).isNotEmpty());
  }
}
