package dev.faultline.intake;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import dev.faultline.intake.NetSnmp.Informer;
import dev.faultline.intake.NetSnmp.Signer;
import dev.faultline.platformtest.LocalService;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.snmp4j.security.USM;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.test.context.TestPropertySource;
import tools.jackson.databind.JsonNode;

@TestPropertySource(properties = ListenerTest.NO_ROOM)
class InformsIT extends ListenerTest {

  private record Ours(String engine, int boots) {}

  private record Informing(UUID tenant, String source, String user) {}

  @Autowired private ConfigurableApplicationContext service;
  @Autowired private USM trapUsm;

  @AfterEach
  void bringKafkaBack() {
    LocalService.KAFKA.resume();
  }

  private Ours ours() {
    return database
        .sql(
            """
            select encode(engine_id, 'hex') as engine, boots from intake_engine
            where instance = ?
            """)
        .param(service.getEnvironment().getProperty("faultline.snmp.instance"))
        .query((row, number) -> new Ours(row.getString("engine"), row.getInt("boots")))
        .single();
  }

  private Informing informing(String profile) {
    UUID tenant = operator(false);
    Calls admin = admin(tenant);
    String login = admin.made(Calls.PROFILES, profile(profile)).get("id").asString();
    JsonNode made = admin.made(Calls.SOURCES, inform("NR-AGG-03", login));
    return new Informing(tenant, made.get("id").asString(), made.get("informUser").asString());
  }

  private boolean isAnswered(String user) throws Exception {
    return new Informer(user).isAnswered(listener.port(), 5, 2);
  }

  private JsonNode next(String source) throws Exception {
    ConsumerRecord<String, String> stored = records.of(source).poll(20, TimeUnit.SECONDS);
    assertThat(stored).as("an event of source " + source).isNotNull();
    return Calls.JSON.readTree(stored.value());
  }

  @Test
  void sourceOfInformsNamesOurEngineId() {
    Informing device = informing("Core routers");

    assertThat(
            admin(device.tenant())
                .get(Calls.SOURCES + "/" + device.source())
                .body()
                .get("informEngineId")
                .asString())
        .isEqualTo(ours().engine());
  }

  @Test
  void f08T03_informIsAnsweredOnlyWhenKafkaHasTheEvent() throws Exception {
    Informing device = informing("Core routers");
    assertThat(isAnswered(device.user())).isTrue();
    JsonNode event = next(device.source());
    assertThat(event.get("channel").asString()).isEqualTo("SNMP_INFORM");
    assertThat(event.get("trust").asString()).isEqualTo("HIGH");
    assertThat(event.get("sourceSeq").toString()).isEqualTo("{\"boots\":null,\"ticks\":123456}");
    assertThat(event.get("snmp").get("trapOid").asString()).isEqualTo(NetSnmp.LINK_DOWN);
    assertThat(event.get("snmp").get("varbinds")).hasSize(1);
    records.of(device.source()).clear();

    LocalService.KAFKA.pause();
    assertThat(new Informer(device.user()).isAnswered(listener.port(), 0, 5)).isFalse();
    LocalService.KAFKA.resume();

    assertThat(new Informer(device.user()).isAnswered(listener.port(), 10, 3)).isTrue();
    next(device.source());
    records.of(device.source()).clear();
    assertThat(isAnswered(device.user())).isTrue();
    next(device.source());
  }

  @Test
  void f08T12_madeUserSaysWhichOperatorAnInformBelongsTo() throws Exception {
    Informing veldmark = informing("Core routers");
    Informing ostrel = informing("Core routers");
    assertThat(veldmark.user()).isNotEqualTo(ostrel.user());

    assertThat(isAnswered(veldmark.user())).isTrue();
    assertThat(next(veldmark.source()).get("tenantId").asString())
        .isEqualTo(veldmark.tenant().toString());
    assertThat(records.of(ostrel.source())).isEmpty();
    assertThat(isAnswered(ostrel.user())).isTrue();
    assertThat(next(ostrel.source()).get("tenantId").asString())
        .isEqualTo(ostrel.tenant().toString());
    assertThat(rows(ostrel.tenant(), "engine_key")).isEqualTo(1);
  }

  @Test
  void f08T12_userForTrapsSendsNoInformsAndUserForInformsNoTraps() throws Exception {
    Informing device = informing("Core routers");
    assertThat(isAnswered(device.user())).isTrue();
    next(device.source());
    records.of(device.source()).clear();
    String engine = engine();
    String traps = source(admin(operator(false)), profile("Core routers"), engine);

    double strangers = counted("UNKNOWN_USER");
    assertThat(new Informer("nms").isAnswered(listener.port(), 0, 2)).isFalse();
    assertThat(counted("UNKNOWN_USER")).isGreaterThan(strangers);
    await()
        .atMost(Duration.ofSeconds(5))
        .untilAsserted(
            () ->
                assertThat(quarantined(ours().engine() + "/nms"))
                    .isNotEmpty()
                    .allMatch(kept -> kept.get("channel").asString().equals("SNMP_INFORM")));
    isSoonRejected("unregistered", traps, new Informer("nms").addressedTo(engine));
    arrives(traps, Signer.standard(engine).linkDown(1, 1_000));
    Ours ours = ours();
    byte[] trap =
        new Signer(ours.engine(), device.user(), "SHA-256", AUTH, "AES", PRIVACY)
            .linkDown(ours.boots(), trapUsm.getEngineTime());
    isRejected("unregistered", device.source(), trap);
  }

  @Test
  void f08T13_informGoesOnAfterARestartAndACaughtOneDoesNot() throws Exception {
    Informing device = informing("Core routers");
    Ours before = ours();
    byte[] caught = new Informer(device.user()).caughtOnItsWay(listener.port());
    next(device.source());
    assertThat(NetSnmp.answer("127.0.0.1", listener.port(), caught)).isPresent();
    next(device.source());

    service.pause();
    service.restart();

    assertThat(ours()).isEqualTo(new Ours(before.engine(), before.boots() + 1));
    records.of(device.source()).clear();
    double synced = discovered();
    send(caught);
    assertThat(records.of(device.source()).poll(2, TimeUnit.SECONDS)).isNull();
    assertThat(discovered()).isEqualTo(synced + 1);
    assertThat(isAnswered(device.user())).isTrue();
    next(device.source());
  }

  private double discovered() {
    return metrics.get("faultline.intake.discovery").counter().count();
  }

  @Test
  void devicesThatCountAlikeAreAllAnswered() throws Exception {
    Informing first = informing("Core routers");
    Informing second = informing("Core routers");
    assertThat(isAnswered(first.user())).isTrue();
    assertThat(isAnswered(second.user())).isTrue();

    LocalService.KAFKA.pause();
    List<CompletableFuture<Boolean>> answers =
        List.of(
            CountingDevice.informs(first.user(), 7, listener.port()),
            CountingDevice.informs(second.user(), 7, listener.port()),
            CountingDevice.informs(second.user(), 8, listener.port()));
    TimeUnit.MILLISECONDS.sleep(1_500);
    assertThat(answers).noneMatch(CompletableFuture::isDone);
    LocalService.KAFKA.resume();

    for (CompletableFuture<Boolean> answer : answers) {
      assertThat(answer.get(20, TimeUnit.SECONDS)).isTrue();
    }
  }

  @Test
  void informOfVersion2cIsAnsweredFromARegisteredAddress() throws Exception {
    sender = "127.0.0.89";
    UUID tenant = operator(true);
    Calls admin = admin(tenant);
    byte[] message = NetSnmp.informOfVersion2c(COMMUNITY);
    assertThat(setRanges(tenant, List.of("127.0.0.88/30")).status()).isEqualTo(200);
    try {
      String source = admin.made(Calls.SOURCES, v2c("NR-OLD-1", sender)).get("id").asString();
      assertThat(arrives(source, message).get("channel").asString()).isEqualTo("SNMP_INFORM");

      byte[] answer = NetSnmp.answer(sender, listener.port(), message).orElseThrow();

      assertThat(HexFormat.of().formatHex(answer))
          .contains(HexFormat.of().formatHex(COMMUNITY.getBytes()) + "a2");
      assertThat(NetSnmp.answer("127.0.0.90", listener.port(), message)).isEmpty();
    } finally {
      setRanges(tenant, List.of());
    }
  }

  @Test
  void ourOwnEngineIdBelongsToNoDevice() {
    Calls admin = admin(operator(false));
    String login = admin.made(Calls.PROFILES, profile("Core routers")).get("id").asString();

    refused(
        admin.post(Calls.SOURCES, trap("NR-AGG-03", login, ours().engine())), 409, "binding-taken");
  }
}
