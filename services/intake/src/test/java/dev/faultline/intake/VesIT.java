package dev.faultline.intake;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import dev.faultline.intake.adapter.in.ves.VesConnector;
import dev.faultline.platform.tenancy.TenantContext;
import dev.faultline.platformtest.LocalService;
import dev.faultline.platformtest.PinnedImages;
import dev.faultline.platformtest.TestIdentity;
import io.micrometer.core.instrument.Counter;
import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.SocketException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.ssl.SslBundle;
import org.springframework.boot.ssl.pem.PemSslStoreBundle;
import org.springframework.boot.ssl.pem.PemSslStoreDetails;
import org.springframework.test.context.TestPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

@TestPropertySource(properties = ListenerTest.NO_ROOM)
class VesIT extends ListenerTest {

  private static final AtomicInteger ADDRESSES = new AtomicInteger();
  private static final String SINGLE = "/eventListener/v7";
  private static final String BATCH = SINGLE + "/eventBatch";
  private static final SSLContext TRUST =
      SslBundle.of(
              new PemSslStoreBundle(
                  null, PemSslStoreDetails.forCertificate(IntakeServices.SERVER.certificate())))
          .createSslContext();

  private record Device(String source, String user, String secret, String address) {

    Device with(String other) {
      return new Device(source, user, other, address);
    }

    Device at(String other) {
      return new Device(source, user, secret, other);
    }
  }

  private record Reply(int code, String head, String body) {

    boolean has(String header) {
      return head.toLowerCase().contains(header.toLowerCase());
    }

    void isRefused(int wanted, String text) {
      assertThat(code).as(body).isEqualTo(wanted);
      JsonNode fault = Calls.JSON.readTree(body).at("/requestError/serviceException");
      assertThat(fault.get("messageId").asString()).isEqualTo("SVC0001");
      assertThat(fault.get("text").asString()).contains(text);
    }
  }

  @Autowired private VesConnector connector;

  private UUID tenant;
  private Device device;

  @BeforeEach
  void registerTheDevice() throws Exception {
    tenant = operator(false);
    device = registered(tenant);
  }

  @AfterEach
  void bringKafkaBack() {
    LocalService.KAFKA.resume();
  }

  @Test
  void f09T04_goodFaultIsAcceptedAndMakesOneRecord() throws Exception {
    ObjectNode fault = VesMessages.fault();

    Reply reply = post(device, SINGLE, VesMessages.single(fault));

    assertThat(reply.code()).as(reply.body()).isEqualTo(202);
    assertThat(reply.body()).isEmpty();
    ConsumerRecord<String, String> stored = next(device);
    assertThat(stored.key()).isEqualTo(tenant + ":" + device.source());
    JsonNode event = Calls.JSON.readTree(stored.value());
    JsonNode schema =
        Calls.JSON
            .readTree(
                PinnedImages.REPOSITORY
                    .resolve("contracts/events/intake.raw-event.v4.schema.json")
                    .toFile())
            .get("properties");
    assertThat(event.propertyNames()).containsExactlyInAnyOrderElementsOf(schema.propertyNames());
    assertThat(event.get("sourceSeq").propertyNames())
        .containsExactlyInAnyOrderElementsOf(
            schema.get("sourceSeq").get("properties").propertyNames());
    assertThat(event.get("tenantId").asString()).isEqualTo(tenant.toString());
    assertThat(event.get("channel").asString()).isEqualTo("VES");
    assertThat(event.get("trust").asString()).isEqualTo("HIGH");
    assertThat(event.get("sourceTime").asString()).isEqualTo("2027-01-01T00:00:00.000001Z");
    assertThat(event.get("sourceSeq").get("sequence").asInt()).isEqualTo(3);
    assertThat(event.get("sourceSeq").get("eventId"))
        .isEqualTo(fault.get("commonEventHeader").get("eventId"));
    assertThat(event.get("ves")).isEqualTo(fault);
    assertThat(event.get("snmp").isNull()).isTrue();
    assertThat(event.get("syslog").isNull()).isTrue();
    assertThat(UUID.fromString(event.get("messageId").asString()).version()).isEqualTo(8);
    assertThat(records.of(device.source()).poll(500, TimeUnit.MILLISECONDS)).isNull();
    assertThat(seen().get("lastEventAt").isNull()).isFalse();
    assertThat(seen().get("trust").asString()).isEqualTo("HIGH");
  }

  @Test
  void f09T04_faultWithoutItsConditionIsRefused() throws Exception {
    ObjectNode fault = VesMessages.fault();
    fault.withObject("faultFields").remove("alarmCondition");

    post(device, SINGLE, VesMessages.single(fault)).isRefused(400, "alarmCondition");

    assertNothingArrived();
    assertThat(seen().get("lastRejection").get("reason").asString()).isEqualTo("MALFORMED");
  }

  @Test
  void f09T05_limitsHold() throws Exception {
    double before = answered(413);
    String large = "{\"event\":\"" + "x".repeat(1_153_434) + "\"}";
    post(device, SINGLE, large).isRefused(413, "1 MiB");
    chunked(device, SINGLE, large).isRefused(413, "1 MiB");
    assertThat(answered(413)).isEqualTo(before + 2);
    post(device, SINGLE, "{\"event\":" + "[".repeat(20) + "]".repeat(20) + "}")
        .isRefused(400, "nesting depth");
    post(device, BATCH, VesMessages.batch(Collections.nCopies(101, VesMessages.fault())))
        .isRefused(400, "1 to 100");
    assertNothingArrived();
  }

  @Test
  void f09T06_fiveWrongSecretsCloseTheDoorForThatAddressOnly() throws Exception {
    Device guesser = device.with("guess");
    for (int number = 0; number < 5; number++) {
      Reply reply = post(guesser, SINGLE, VesMessages.single(VesMessages.fault()));
      reply.isRefused(401, "wrong");
      assertThat(reply.has("WWW-Authenticate: Basic")).isTrue();
    }

    Reply closed = post(device, SINGLE, VesMessages.single(VesMessages.fault()));
    closed.isRefused(401, "Wait");
    assertThat(closed.has("Retry-After: ")).isTrue();
    assertNothingArrived();
    assertThat(seen().get("lastRejection").get("reason").asString()).isEqualTo("WRONG_SECRET");

    Device elsewhere = device.at("127.0.72.1");
    assertThat(post(elsewhere, SINGLE, VesMessages.single(VesMessages.fault())).code())
        .isEqualTo(202);
    next(device);
  }

  @Test
  void f09T09_batchIsAllOrNothing() throws Exception {
    ObjectNode bad = VesMessages.fault();
    bad.withObject("commonEventHeader").put("priority", "Very");
    post(device, BATCH, VesMessages.batch(List.of(VesMessages.fault(), bad, VesMessages.fault())))
        .isRefused(400, "priority");
    assertNothingArrived();

    assertThat(
            post(
                    device,
                    BATCH,
                    VesMessages.batch(List.of(VesMessages.fault(), VesMessages.of("heartbeat"))))
                .code())
        .isEqualTo(202);
    assertThat(domainOf(next(device))).isEqualTo("fault");
    assertThat(domainOf(next(device))).isEqualTo("heartbeat");
  }

  @Test
  void repeatIsAcceptedAndNotPublished() throws Exception {
    String fault = VesMessages.single(VesMessages.fault());
    assertThat(post(device, SINGLE, fault).code()).isEqualTo(202);
    next(device);
    double before = metrics.counter("faultline.ves.repeat").count();

    assertThat(post(device, SINGLE, fault).code()).isEqualTo(202);

    assertThat(metrics.counter("faultline.ves.repeat").count()).isEqualTo(before + 1);
    assertNothingArrived();
  }

  @Test
  void f09T12_stoppedKafkaIsAnsweredWith503AndNothingIsForgotten() throws Exception {
    String fault = VesMessages.single(VesMessages.fault());
    LocalService.KAFKA.pause();

    Reply refused = post(device, SINGLE, fault);
    refused.isRefused(503, "again");
    assertThat(refused.has("Retry-After: 5")).isTrue();

    LocalService.KAFKA.resume();
    await()
        .atMost(Duration.ofSeconds(60))
        .pollInterval(Duration.ofSeconds(1))
        .until(() -> post(device, SINGLE, fault).code() == 202);
    String id = idOf(next(device));
    ConsumerRecord<String, String> late = records.of(device.source()).poll(2, TimeUnit.SECONDS);
    assertThat(late == null || idOf(late).equals(id)).isTrue();
  }

  @Test
  void f09T12_copyThatComesWhileTheFirstIsOnItsWayHasToComeAgain() throws Exception {
    assertThat(post(device, SINGLE, VesMessages.single(VesMessages.fault())).code()).isEqualTo(202);
    next(device);
    double before = received();
    String fault = VesMessages.single(VesMessages.fault());
    LocalService.KAFKA.pause();
    CompletableFuture<Reply> first =
        CompletableFuture.supplyAsync(() -> unchecked(device, SINGLE, fault));
    await().atMost(Duration.ofSeconds(5)).until(() -> received() == before + 1);

    post(device, SINGLE, fault).isRefused(503, "again");
    LocalService.KAFKA.resume();

    assertThat(first.get(20, TimeUnit.SECONDS).code()).isEqualTo(202);
    next(device);
    assertNothingArrived();
  }

  @Test
  void eachDeviceSpeaksForItsOwnOperator() throws Exception {
    UUID ostrel = operator(false);
    Device other = registered(ostrel);

    assertThat(post(other, SINGLE, VesMessages.single(VesMessages.fault())).code()).isEqualTo(202);

    assertThat(next(other).key()).isEqualTo(ostrel + ":" + other.source());
    assertNothingArrived();
    post(new Device(device.source(), other.user(), device.secret(), device.address()), SINGLE, "{}")
        .isRefused(401, "wrong");
  }

  @Test
  void passwordIsShownOnceAndStoredAsItsHash() {
    assertThat(device.secret()).matches("[A-Za-z0-9_-]{43}");
    JsonNode source = seen();
    assertThat(source.get("ves").get("userName").asString()).isEqualTo(device.user());
    assertThat(source.get("ves").get("hasSecret").asBoolean()).isTrue();
    assertThat(source.get("ves").get("url").asString()).endsWith(SINGLE);
    assertThat(source.toString()).doesNotContain(device.secret());
    String rows =
        TenantContext.call(
            tenant,
            () ->
                transactions.execute(
                    begun ->
                        database
                            .sql(
                                """
                                select coalesce(string_agg(t::text, ' '), '') from (
                                  select b::text as t from source_binding b
                                  union all select e::text from event_source e
                                  union all select i::text from idempotency_key i) t
                                """)
                            .query(String.class)
                            .single()));
    assertThat(rows).contains(device.user()).doesNotContain(device.secret());
  }

  @Test
  void newPasswordEndsTheOldOne() throws Exception {
    String path = Calls.SOURCES + "/" + device.source();
    Calls admin = admin(tenant);
    refused(admin.put(path + "/ves-secret", "\"1\"", null), 412, "changed-meanwhile");

    Device renewed =
        device.with(
            admin
                .put(path + "/ves-secret", admin.get(path).tag(), null)
                .body()
                .get("secret")
                .asString());

    await().atMost(Duration.ofSeconds(10)).until(() -> knock(renewed.at("127.0.72.2")) == 405);
    assertThat(knock(device)).isEqualTo(401);
  }

  @Test
  void switchedOffDeviceIsUnknown() throws Exception {
    String path = Calls.SOURCES + "/" + device.source();
    Calls admin = admin(tenant);
    admin.put(
        path,
        admin.get(path).tag(),
        Map.of("name", seen().get("name").asString(), "channel", "VES", "enabled", false));

    await().atMost(Duration.ofSeconds(10)).until(() -> knock(device) == 401);
    assertThat(seen().get("ves").get("hasSecret").asBoolean()).isTrue();
  }

  @Test
  void onlyWhoManagesSourcesMakesPasswordsAndOnlyForVes() {
    String path = Calls.SOURCES + "/" + device.source() + "/ves-secret";
    refused(
        new Calls(client, TestIdentity.shared().staff(tenant, "noc_operator"))
            .put(path, "\"2\"", null),
        403,
        "permission-denied");
    refused(admin(operator(false)).put(path, "\"2\"", null), 404, "source-not-found");
    refused(admin(tenant).put(path, null, null), 428, "if-match-missing");
    Calls admin = admin(tenant);
    String login = admin.made(Calls.PROFILES, profile("traps")).get("id").asString();
    String trap =
        admin.made(Calls.SOURCES, trap("NR-AGG-03", login, engine())).get("id").asString();
    refused(
        admin.put(Calls.SOURCES + "/" + trap + "/ves-secret", "\"1\"", null), "no-ves", "/channel");
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "/actuator/health",
        "/api/intake/v1/sources",
        "/eventListener/v7/",
        "/eventListener/v7;a=b",
        "/eventListener/v7/../../actuator/health",
        "/"
      })
  void nothingElseIsBehindThePort(String path) throws Exception {
    assertThat(call(device.with("guess"), "GET", path, "").code()).isIn(400, 401);
    assertThat(call(device, "GET", path, "").code()).isIn(400, 404);
  }

  @Test
  void eventsHaveNoOtherDoor() {
    assertThat(admin(tenant).post(SINGLE, Map.of()).status()).isEqualTo(404);
    assertThat(new Calls(client, "none").post(SINGLE, Map.of()).status()).isEqualTo(401);
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "Basic", "Basic !!!", "Basic bm9jb2xvbg==", "Bearer abc", "Digest x"})
  void unreadableLoginIsNoLogin(String login) throws Exception {
    send(device, "POST", SINGLE, login, "Content-Length: 2\r\n", "{}".getBytes(UTF_8))
        .isRefused(401, "wrong");
  }

  @Test
  void bodyThatTricklesInIsCutOff() throws Exception {
    long begin = System.nanoTime();
    try (SSLSocket socket = connect(device)) {
      OutputStream out = socket.getOutputStream();
      out.write(head("POST", SINGLE, basic(device), "Content-Length: 1000\r\n"));
      CompletableFuture<Void> trickle = CompletableFuture.runAsync(() -> trickle(out));
      String reply = new String(socket.getInputStream().readAllBytes(), UTF_8);

      assertThat(reply).startsWith("HTTP/1.1 408");
      assertThat(Duration.ofNanos(System.nanoTime() - begin))
          .isBetween(Duration.ofSeconds(28), Duration.ofSeconds(38));
      trickle.cancel(true);
    }
  }

  @Test
  void slowSenderHoldsOnlyTheRoomOfItsOwnOperator() throws Exception {
    Device other = registered(operator(false));
    List<SSLSocket> slow = new ArrayList<>();
    try {
      for (int number = 0; number < 5; number++) {
        SSLSocket socket = connect(device);
        slow.add(socket);
        OutputStream out = socket.getOutputStream();
        out.write(head("POST", SINGLE, basic(device), "Content-Length: 1000000\r\n"));
        out.write(new byte[990_000]);
        out.flush();
      }
      await()
          .atMost(Duration.ofSeconds(8))
          .until(() -> post(device, SINGLE, VesMessages.single(VesMessages.fault())).code() == 503);

      assertThat(post(other, SINGLE, VesMessages.single(VesMessages.fault())).code())
          .isEqualTo(202);
    } finally {
      for (SSLSocket socket : slow) {
        socket.close();
      }
    }
  }

  private static void trickle(OutputStream out) {
    try {
      for (int number = 0; number < 60; number++) {
        out.write(' ');
        out.flush();
        TimeUnit.SECONDS.sleep(1);
      }
    } catch (IOException closed) {
      assertThat(closed).isNotNull();
    } catch (InterruptedException ended) {
      Thread.currentThread().interrupt();
    }
  }

  private Device registered(UUID operator) throws Exception {
    Calls admin = admin(operator);
    String name = "NR-" + UUID.randomUUID().toString().substring(0, 8);
    JsonNode made =
        admin.made(Calls.SOURCES, Map.of("name", name, "channel", "VES", "enabled", true));
    assertThat(made.get("ves").get("hasSecret").asBoolean()).isFalse();
    String id = made.get("id").asString();
    JsonNode access = admin.put(Calls.SOURCES + "/" + id + "/ves-secret", "\"1\"", null).body();
    Device known =
        new Device(
            id,
            access.get("userName").asString(),
            access.get("secret").asString(),
            "127.0.71." + ADDRESSES.incrementAndGet());
    await()
        .atMost(Duration.ofSeconds(20))
        .ignoreExceptionsInstanceOf(IOException.class)
        .until(() -> knock(known) == 405);
    return known;
  }

  private int knock(Device who) throws IOException {
    return call(who, "GET", SINGLE, "").code();
  }

  private Reply post(Device who, String path, String body) throws IOException {
    return call(who, "POST", path, body);
  }

  private Reply unchecked(Device who, String path, String body) {
    try {
      return post(who, path, body);
    } catch (IOException failure) {
      throw new UncheckedIOException(failure);
    }
  }

  private Reply call(Device who, String method, String path, String body) throws IOException {
    byte[] content = body.getBytes(UTF_8);
    return send(
        who, method, path, basic(who), "Content-Length: " + content.length + "\r\n", content);
  }

  private Reply chunked(Device who, String path, String body) throws IOException {
    byte[] content =
        (Integer.toHexString(body.length()) + "\r\n" + body + "\r\n0\r\n\r\n").getBytes(UTF_8);
    return send(who, "POST", path, basic(who), "Transfer-Encoding: chunked\r\n", content);
  }

  private Reply send(
      Device who, String method, String path, String login, String more, byte[] content)
      throws IOException {
    try (SSLSocket socket = connect(who)) {
      OutputStream out = socket.getOutputStream();
      out.write(head(method, path, login, more));
      out.write(content);
      out.flush();
      String[] parts =
          new String(socket.getInputStream().readAllBytes(), UTF_8).split("\r\n\r\n", 2);
      if (parts.length < 2) {
        throw new SocketException("no answer");
      }
      return new Reply(Integer.parseInt(parts[0].substring(9, 12)), parts[0], parts[1]);
    }
  }

  private static byte[] head(String method, String path, String login, String more) {
    return (method
            + " "
            + path
            + " HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n"
            + (login.isEmpty() ? "" : "Authorization: " + login + "\r\n")
            + more
            + "\r\n")
        .getBytes(UTF_8);
  }

  private static String basic(Device who) {
    return "Basic "
        + Base64.getEncoder().encodeToString((who.user() + ":" + who.secret()).getBytes(UTF_8));
  }

  private SSLSocket connect(Device who) throws IOException {
    SSLSocket socket =
        (SSLSocket)
            TRUST
                .getSocketFactory()
                .createSocket(
                    InetAddress.getLoopbackAddress(),
                    connector.port(),
                    InetAddress.getByName(who.address()),
                    0);
    socket.setSoTimeout(60_000);
    return socket;
  }

  private JsonNode seen() {
    return admin(tenant).get(Calls.SOURCES + "/" + device.source()).body();
  }

  private ConsumerRecord<String, String> next(Device from) throws InterruptedException {
    ConsumerRecord<String, String> stored = records.of(from.source()).poll(20, TimeUnit.SECONDS);
    assertThat(stored).as("a record on the topic").isNotNull();
    return stored;
  }

  private void assertNothingArrived() throws InterruptedException {
    assertThat(records.of(device.source()).poll(500, TimeUnit.MILLISECONDS)).isNull();
  }

  private static String domainOf(ConsumerRecord<String, String> stored) {
    return Calls.JSON.readTree(stored.value()).at("/ves/commonEventHeader/domain").asString();
  }

  private static String idOf(ConsumerRecord<String, String> stored) {
    return Calls.JSON.readTree(stored.value()).get("messageId").asString();
  }

  private double received() {
    return metrics.counter("faultline.intake.received", "channel", "VES").count();
  }

  private double answered(int code) {
    Counter counter =
        metrics.find("faultline.ves.response").tag("code", Integer.toString(code)).counter();
    return counter == null ? 0 : counter.count();
  }
}
