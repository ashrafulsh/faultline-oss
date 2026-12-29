package dev.faultline.intake;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.awaitility.Awaitility.await;

import dev.faultline.intake.Calls.Answer;
import dev.faultline.intake.NetSnmp.Signer;
import dev.faultline.intake.application.ClockStore;
import dev.faultline.intake.application.ClockStore.Heard;
import dev.faultline.intake.domain.EngineClock;
import dev.faultline.intake.domain.EngineId;
import dev.faultline.platform.tenancy.TenantContext;
import dev.faultline.platformtest.PinnedImages;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.header.Header;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.snmp4j.security.USM;
import org.snmp4j.security.UsmUserEntry;
import org.snmp4j.smi.OctetString;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.ConfigurableApplicationContext;
import tools.jackson.databind.JsonNode;

@ExtendWith(OutputCaptureExtension.class)
class TrapsIT extends ListenerTest {

  @Autowired private ClockStore clocks;
  @Autowired private USM trapUsm;
  @Autowired private ConfigurableApplicationContext service;

  @Test
  void trapsArriveAgainAfterAPauseOfTheService() throws Exception {
    String engine = engine();
    String source = source(admin(operator(false)), profile("Core routers"), engine);
    byte[] message = Signer.standard(engine).linkDown(1, 1_000);
    arrives(source, message);

    service.pause();
    service.restart();
    records.of(source).clear();

    arrives(source, message);
  }

  @Test
  void f08T02_signedTrapArrivesUnderItsOperatorWithItsValues() throws Exception {
    UUID tenant = operator(false);
    String engine = engine();
    String source = source(admin(tenant), profile("Core routers"), engine);
    byte[] message =
        Signer.standard(engine)
            .trap(
                "authPriv",
                3,
                1_000,
                NetSnmp.IF_INDEX,
                "i",
                "7",
                "1.3.6.1.2.1.31.1.1.1.1.7",
                "s",
                "xe-0/0/7",
                "1.3.6.1.4.1.32473.1",
                "x",
                "00ff",
                "1.3.6.1.4.1.32473.2",
                "a",
                "10.1.2.3");
    arrives(source, message);
    send(message);

    ConsumerRecord<String, String> stored = records.of(source).poll(20, TimeUnit.SECONDS);

    assertThat(stored).isNotNull();
    assertThat(stored.key()).isEqualTo(tenant + ":" + source);
    JsonNode event = Calls.JSON.readTree(stored.value());
    assertThat(event.propertyNames())
        .containsExactlyInAnyOrderElementsOf(
            Calls.JSON
                .readTree(
                    PinnedImages.REPOSITORY
                        .resolve("contracts/events/intake.raw-event.v4.schema.json")
                        .toFile())
                .get("properties")
                .propertyNames());
    assertThat(event.get("tenantId").asString()).isEqualTo(tenant.toString());
    assertThat(event.get("sourceId").asString()).isEqualTo(source);
    assertThat(event.get("trust").asString()).isEqualTo("HIGH");
    assertThat(event.get("channel").asString()).isEqualTo("SNMP_TRAP");
    assertThat(event.get("repeatCount").asInt()).isEqualTo(1);
    assertThat(event.get("truncated").asBoolean()).isFalse();
    assertThat(event.get("sourceSeq").toString()).isEqualTo("{\"boots\":3,\"ticks\":123456}");
    assertThat(event.get("snmp").get("trapOid").asString()).isEqualTo(NetSnmp.LINK_DOWN);
    assertThat(event.get("snmp").get("varbinds").valueStream())
        .extracting(
            value -> value.get("oid").asString(),
            value -> value.get("type").asString(),
            value -> value.get("value").asString())
        .containsExactly(
            tuple(NetSnmp.IF_INDEX, "Integer32", "7"),
            tuple("1.3.6.1.2.1.31.1.1.1.1.7", "OctetString", "xe-0/0/7"),
            tuple("1.3.6.1.4.1.32473.1", "OctetStringHex", "00ff"),
            tuple("1.3.6.1.4.1.32473.2", "IpAddress", "10.1.2.3"));
    assertThat(stored.headers())
        .extracting(Header::key, header -> new String(header.value(), UTF_8))
        .contains(
            tuple("message_id", event.get("messageId").asString()),
            tuple("tenant_id", tenant.toString()),
            tuple("type", "raw-event"),
            tuple("schema_version", "4"),
            tuple("occurred_at", event.get("receivedAt").asString()));
  }

  @ParameterizedTest
  @CsvSource({
    "SHA_512, SHA-512, AES_256, STANDARD, AES-256, HIGH",
    "SHA_512, SHA-512, AES_256, THREE_DES, AES-256-C, HIGH",
    "SHA_384, SHA-384, AES_256, STANDARD, AES-256, HIGH",
    "SHA_1, SHA, AES_128, STANDARD, AES, LOW"
  })
  void f08T04_everyLoginOfTheListIsUnderstood(
      String auth,
      String netAuth,
      String privacy,
      String extension,
      String netPrivacy,
      String trust)
      throws Exception {
    String engine = engine();
    String source =
        source(
            admin(operator(true)),
            with(
                profile("Core routers"),
                Map.of(
                    "authProtocol", auth, "privacyProtocol", privacy, "keyExtension", extension)),
            engine);

    JsonNode event =
        arrives(
            source,
            new Signer(engine, "nms", netAuth, AUTH, netPrivacy, PRIVACY).linkDown(1, 1_000));

    assertThat(event.get("trust").asString()).isEqualTo(trust);
  }

  @Test
  void f08T05_version2cCountsOnlyFromARegisteredAddress(CapturedOutput output) throws Exception {
    sender = "127.0.0.77";
    UUID tenant = operator(true);
    Calls admin = admin(tenant);
    byte[] message = NetSnmp.version2c(COMMUNITY);
    int before = quarantined("version 2c").size();

    isRejected("unregistered", "nobody", message);

    await().atMost(Duration.ofSeconds(5)).until(() -> quarantined("version 2c").size() > before);
    JsonNode kept = quarantined("version 2c").getFirst();
    assertThat(kept.get("address").asString()).isEqualTo("127.0.0.77");
    assertThat(kept.get("reason").asString()).isEqualTo("UNREGISTERED");
    assertThat(kept.get("sample").isNull()).isTrue();

    assertThat(setRanges(tenant, List.of("127.0.0.76/30")).status()).isEqualTo(200);
    try {
      String source = admin.made(Calls.SOURCES, v2c("NR-OLD-1", "127.0.0.77")).get("id").asString();
      assertThat(arrives(source, message).get("trust").asString()).isEqualTo("LOW");
      isRejected("unregistered", source, NetSnmp.version2c("some-other-community"));

      for (List<String> elsewhere : List.of(List.<String>of(), List.of("127.0.0.80/30"))) {
        setRanges(tenant, elsewhere);
        isSoonRejected("unregistered", source, message);
        setRanges(tenant, List.of("127.0.0.76/30"));
        arrives(source, message);
      }

      String path = Calls.SOURCES + "/" + source;
      Map<String, Object> standing = v2c("NR-OLD-1", "127.0.0.77");
      Map<String, Object> off = with(without(standing, "v2cCommunity"), Map.of("enabled", false));
      assertThat(admin.put(path, "\"1\"", off).status()).isEqualTo(200);
      isSoonRejected("unregistered", source, message);
      assertThat(admin.put(path, "\"2\"", standing).status()).isEqualTo(200);
      arrives(source, message);

      await()
          .atMost(Duration.ofSeconds(20))
          .until(() -> rows(tenant, "source_binding where seen_at is not null") == 1);
      Answer unchanged = admin.put(path, "\"3\"", without(standing, "v2cCommunity"));
      assertThat(unchanged.status()).isEqualTo(200);
      assertThat(unchanged.body().get("version").asInt()).isEqualTo(3);
      assertThat(rows(tenant, "source_binding where seen_at is not null")).isEqualTo(1);

      tenants.learn(tenants.find(tenant).orElseThrow(), "{\"allowLegacySnmp\":false}", 2);
      assertThat(setRanges(tenant, List.of("127.0.0.72/29")).status()).isEqualTo(200);
      isSoonRejected("unregistered", source, message);
      await()
          .atMost(Duration.ofSeconds(20))
          .until(() -> rows(tenant, "source_binding where seen_at is not null") == 1);
    } finally {
      setRanges(tenant, List.of());
    }
    assertThat(output.getAll()).doesNotContain(COMMUNITY);
  }

  @Test
  void f08T07_forgedTrapIsCountedAndLeavesNothing(CapturedOutput output) throws Exception {
    sender = "127.0.0.79";
    String engine = engine();
    String source = source(admin(operator(false)), profile("Core routers"), engine);
    Signer device = Signer.standard(engine);
    arrives(source, device.linkDown(1, 1_000));
    Instant known = Instant.now();

    isRejected("bad_digest", source, device.with("another-phrase").linkDown(1, 1_001));
    byte[] torn = device.linkDown(1, 1_002);
    torn[torn.length - 1] ^= 1;
    isRejected("bad_digest", source, torn);

    TimeUnit.MILLISECONDS.sleep(1_500);
    assertThat(quarantined(engine))
        .filteredOn(kept -> Instant.parse(kept.get("receivedAt").asString()).isAfter(known))
        .isEmpty();
    assertThat(output.getAll()).doesNotContain("were not written down");
  }

  @Test
  void strangersLandInTheQuarantineOnlyThePlatformSees() throws Exception {
    sender = "127.0.0.78";
    String engine = engine();
    Calls admin = admin(operator(false));
    byte[] stranger = Signer.standard(engine).linkDown(1, 1_000);

    isRejected("unknown_engine", "nobody", stranger);
    String source = source(admin, profile("Core routers"), engine);
    arrives(source, stranger);
    isRejected(
        "unknown_user",
        source,
        new Signer(engine, "guest", "SHA-256", AUTH, "AES", PRIVACY).linkDown(1, 1_001));

    await().atMost(Duration.ofSeconds(5)).until(() -> !quarantined(engine + "/guest").isEmpty());
    JsonNode kept = quarantined(engine + "/nms").getLast();
    assertThat(kept.get("reason").asString()).isEqualTo("UNKNOWN_ENGINE");
    assertThat(kept.get("sample").asString()).startsWith("30").contains(engine);
    assertThat(quarantined(engine + "/guest").getFirst().get("reason").asString())
        .isEqualTo("UNKNOWN_USER");
    refused(admin.get(QUARANTINE), 403, "permission-denied");
    Answer first = platform().get(QUARANTINE + "?limit=1");
    Answer second =
        platform().get(QUARANTINE + "?limit=1&cursor=" + first.body().get("nextCursor").asString());
    assertThat(second.body().get("items").get(0).get("id").asString())
        .isNotEqualTo(first.body().get("items").get(0).get("id").asString());
    refused(platform().get(QUARANTINE + "?cursor=eHg"), 422, "validation");
  }

  @Test
  void sourceShowsItsLastEventAndWhyAMessageWasRejected() throws Exception {
    Calls admin = admin(operator(false));
    String engine = engine();
    String source = source(admin, profile("Core routers"), engine);
    String path = Calls.SOURCES + "/" + source;
    Signer device = Signer.standard(engine);
    JsonNode silent = admin.get(path).body();
    assertThat(silent.get("lastEventAt").isNull()).isTrue();
    assertThat(silent.get("lastRejection").isNull()).isTrue();
    assertThat(silent.get("eventsPerMinute").asInt()).isZero();
    assertThat(silent.get("informEngineId").isNull()).isTrue();

    Instant before = Instant.now();
    arrives(source, device.linkDown(1, 1_000));

    JsonNode heard = admin.get(path).body();
    assertThat(Instant.parse(heard.get("lastEventAt").asString())).isBetween(before, Instant.now());
    assertThat(heard.get("eventsPerMinute").asInt()).isPositive();
    assertThat(admin.get(Calls.SOURCES).body().get("items").get(0)).isEqualTo(heard);

    isRejected("bad_digest", source, device.with("another-phrase").linkDown(1, 1_001));
    assertThat(admin.get(path).body().get("lastRejection").get("reason").asString())
        .isEqualTo("BAD_DIGEST");
    isRejected(
        "unknown_user",
        source,
        new Signer(engine, "wrong-user", "SHA-256", AUTH, "AES", PRIVACY).linkDown(1, 1_002));
    JsonNode refused = admin.get(path).body();
    assertThat(refused.get("lastRejection").get("reason").asString()).isEqualTo("UNKNOWN_USER");
    assertThat(refused.get("lastEventAt")).isEqualTo(heard.get("lastEventAt"));
    assertThat(refused.get("clockSuspect").asBoolean()).isFalse();
  }

  @Test
  void f08T08_hundredCopiesWithinTheWindowAllArrive() throws Exception {
    String engine = engine();
    String source = source(admin(operator(false)), profile("Core routers"), engine);
    byte[] message = Signer.standard(engine).linkDown(1, 1_000);
    arrives(source, message);
    byte[][] copies = new byte[100][];
    Arrays.fill(copies, message);

    send(copies);

    List<ConsumerRecord<String, String>> all = new ArrayList<>();
    await()
        .atMost(Duration.ofSeconds(20))
        .until(
            () -> {
              records.of(source).drainTo(all);
              return events(all) >= 100;
            });
    assertThat(records.of(source).poll(1, TimeUnit.SECONDS)).isNull();
    assertThat(events(all)).isEqualTo(100);
    assertThat(all.stream().map(one -> Calls.JSON.readTree(one.value()).get("messageId")))
        .doesNotHaveDuplicates();
  }

  private static int events(List<ConsumerRecord<String, String>> records) {
    return records.stream()
        .mapToInt(one -> Calls.JSON.readTree(one.value()).get("repeatCount").asInt())
        .sum();
  }

  @Test
  void trapThatIsNotEncryptedIsRefusedAlsoFromAKnownDevice() throws Exception {
    String engine = engine();
    String source = source(admin(operator(false)), profile("Core routers"), engine);
    Signer device = Signer.standard(engine);
    arrives(source, device.linkDown(1, 1_000));

    isRejected(
        "unsupported_level",
        source,
        device.trap("authNoPriv", 1, 1_001, NetSnmp.IF_INDEX, "i", "7"));
    isRejected(
        "unsupported_level",
        source,
        device.trap("noAuthNoPriv", 1, 1_002, NetSnmp.IF_INDEX, "i", "7"));
    isRejected(
        "unsupported_level",
        source,
        device.trap("noAuthNoPriv", 1, 10, NetSnmp.IF_INDEX, "i", "7"));
  }

  @Test
  void f08T11_clockOfAnEngineIsOneForAllItsUsersSoOnlyOneOperatorMayHoldIt() throws Exception {
    String engine = engine();
    String source = source(admin(operator(false)), profile("Core routers"), engine);
    arrives(source, Signer.standard(engine).linkDown(1, 1_000));
    byte[] id = new EngineId(engine).bytes();
    UsmUserEntry known =
        trapUsm.getUserTable().getUser(new OctetString(id), new OctetString("nms"));
    trapUsm
        .getUserTable()
        .addUser(
            new UsmUserEntry(
                id,
                new OctetString("ostrel"),
                known.getUsmUser().getAuthenticationProtocol(),
                known.getAuthenticationKey(),
                known.getUsmUser().getPrivacyProtocol(),
                known.getPrivacyKey()));

    send(new Signer(engine, "ostrel", "SHA-256", AUTH, "AES", PRIVACY).linkDown(40, 1_000));
    assertThat(records.of(source).poll(5, TimeUnit.SECONDS)).isNotNull();

    isRejected("not_in_window", source, Signer.standard(engine).linkDown(1, 1_001));
  }

  @Test
  void f08T14_swappedDeviceIsHeardAgainAfterTheReset() throws Exception {
    UUID tenant = operator(false);
    Calls admin = admin(tenant);
    String engine = engine();
    String source = source(admin, profile("Core routers"), engine);
    Signer device = Signer.standard(engine);
    String path = Calls.SOURCES + "/" + source;
    arrives(source, device.linkDown(40, 1_000));
    await()
        .atMost(Duration.ofSeconds(20))
        .until(() -> rows(tenant, "engine_time where boots = 40") == 1);
    byte[] fromTheNewDevice = device.linkDown(1, 10);
    double suspects = suspects();

    for (int tries = 0; tries < 20; tries++) {
      isRejected("not_in_window", source, fromTheNewDevice);
    }
    assertThat(suspects()).isEqualTo(suspects + 1);
    assertThat(admin.get(path).body().get("clockSuspect").asBoolean()).isTrue();
    assertThat(admin.post(path + "/reset-engine-time", Map.of()).status()).isEqualTo(204);

    assertThat(rows(tenant, "engine_time")).isZero();
    assertThat(suspects()).isEqualTo(suspects);
    assertThat(admin.get(path).body().get("clockSuspect").asBoolean()).isFalse();
    assertThat(admin.get(path).body().get("lastRejection").isNull()).isTrue();
    assertThat(arrives(source, fromTheNewDevice).get("sourceSeq").get("boots").asInt())
        .isEqualTo(1);
    assertThat(
            admin
                .get("/api/intake/v1/audit-events?objectId=" + source)
                .body()
                .get("items")
                .findValuesAsString("action"))
        .containsExactly("event-source.engine-time-reset", "event-source.created");
    refused(
        admin(operator(false)).post(path + "/reset-engine-time", Map.of()),
        404,
        "source-not-found");
  }

  private double suspects() {
    return metrics
        .get("faultline.intake.suspect.sources")
        .tag("reason", "not_in_window")
        .gauge()
        .value();
  }

  @Test
  void f08T13_messageCaughtTenMinutesBeforeARestartIsRefusedAfterIt() throws Exception {
    UUID tenant = operator(false);
    Calls admin = admin(tenant);
    String engine = engine();
    Signer device = Signer.standard(engine);
    String profile = admin.made(Calls.PROFILES, profile("Core routers")).get("id").asString();
    Map<String, Object> wanted = trap("NR-AGG-03", profile, engine);
    String source =
        admin.made(Calls.SOURCES, with(wanted, Map.of("enabled", false))).get("id").asString();
    Instant tenMinutesAgo = Instant.now().minus(Duration.ofMinutes(10));
    TenantContext.run(
        tenant,
        () ->
            clocks.keep(
                tenant,
                Map.of(
                    new EngineId(engine),
                    new Heard(
                        UUID.fromString(source),
                        new EngineClock(7, 5_000, 5_000, tenMinutesAgo)))));

    assertThat(admin.put(Calls.SOURCES + "/" + source, "\"1\"", wanted).status()).isEqualTo(200);

    arrives(source, device.linkDown(7, 5_600));
    isRejected("not_in_window", source, device.linkDown(7, 5_000));
    isRejected("not_in_window", source, device.linkDown(6, 5_600));
  }

  @Test
  void lastMessageOfASilentDeviceIsNotTakenAgain() throws Exception {
    UUID tenant = operator(false);
    Calls admin = admin(tenant);
    String engine = engine();
    String profile = admin.made(Calls.PROFILES, profile("Core routers")).get("id").asString();
    Map<String, Object> wanted = trap("NR-AGG-03", profile, engine);
    String source =
        admin.made(Calls.SOURCES, with(wanted, Map.of("enabled", false))).get("id").asString();
    TenantContext.run(
        tenant,
        () ->
            clocks.keep(
                tenant,
                Map.of(
                    new EngineId(engine),
                    new Heard(
                        UUID.fromString(source),
                        new EngineClock(
                            7, 5_000, 5_000, Instant.now().minus(Duration.ofMinutes(10)))))));
    byte[] last = Signer.standard(engine).linkDown(7, 5_000);
    admin.put(Calls.SOURCES + "/" + source, "\"1\"", wanted);
    isSoonRejected("not_in_window", source, last);
  }

  @Test
  void clockAndKeysOfADeviceAreStoredAndLeaveWithIt() throws Exception {
    UUID tenant = operator(false);
    Calls admin = admin(tenant);
    String engine = engine();
    String source = source(admin, profile("Core routers"), engine);
    arrives(source, Signer.standard(engine).linkDown(9, 1_000));

    await()
        .atMost(Duration.ofSeconds(20))
        .untilAsserted(
            () ->
                assertThat(
                        platform()
                            .get(Calls.OWNERS + "?engineId=" + engine)
                            .body()
                            .get("firstAuthenticatedAt")
                            .isNull())
                    .isFalse());
    assertThat(rows(tenant, "engine_key")).isEqualTo(1);
    assertThat(rows(tenant, "engine_time where boots = 9")).isEqualTo(1);
    admin.delete(Calls.SOURCES + "/" + source, "\"1\"");
    assertThat(rows(tenant, "engine_key")).isZero();
    assertThat(rows(tenant, "engine_time")).isZero();
    isSoonRejected("unknown_engine", source, Signer.standard(engine).linkDown(9, 1_001));
  }
}
