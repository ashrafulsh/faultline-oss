package dev.faultline.intake;

import static dev.faultline.intake.domain.TestAuthority.DEVICE;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import dev.faultline.intake.adapter.in.tls.SyslogTlsListener;
import dev.faultline.intake.domain.TestAuthority;
import dev.faultline.intake.domain.TestAuthority.Issued;
import io.micrometer.core.instrument.Counter;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;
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
import tools.jackson.databind.JsonNode;

class SyslogTlsIT extends ListenerTest {

  private static final AtomicInteger ADDRESSES = new AtomicInteger();
  private static final TestAuthority VELDMARK = TestAuthority.named("Veldmark devices");
  private static final TestAuthority OSTREL = TestAuthority.named("Ostrel devices");

  @Autowired private SyslogTlsListener syslog;

  private final List<Socket> open = new ArrayList<>();
  private String address;
  private UUID tenant;
  private JsonNode authority;
  private String name;
  private String source;

  @BeforeEach
  void registerTheDevice() throws Exception {
    address = "127.0.61." + ADDRESSES.incrementAndGet();
    tenant = operator(false);
    name = "NR-" + UUID.randomUUID().toString().substring(0, 8);
    authority = proven(admin(tenant), VELDMARK);
    source = registeredSource(tenant, authority, VELDMARK, name);
  }

  @AfterEach
  void closeAll() throws Exception {
    for (Socket socket : open) {
      socket.close();
    }
    remove(tenant, authority);
    await().atMost(Duration.ofSeconds(30)).until(() -> connections() == 0);
  }

  @ParameterizedTest
  @ValueSource(strings = {"TLSv1.3", "TLSv1.2"})
  void f09T03_framesArriveHoweverTheyAreCut(String protocol) throws Exception {
    SSLSocket device = connected(context(VELDMARK.device(name)), protocol);
    OutputStream out = device.getOutputStream();

    byte[] cut = frame("in three parts");
    write(out, cut, 0, 2);
    write(out, cut, 2, 40);
    write(out, cut, 40, cut.length);
    out.write(
        (new String(frame("one"), UTF_8) + new String(frame("two\nlines"), UTF_8)).getBytes());

    assertThat(List.of(text(source), text(source), text(source)))
        .containsExactly("in three parts", "one", "two\nlines");
  }

  @Test
  void eventCarriesTheChannelAndHighTrust() throws Exception {
    connected(context(VELDMARK.device(name)), "TLSv1.3").getOutputStream().write(frame("hello"));

    JsonNode event = Calls.JSON.readTree(next(source).value());

    assertThat(event.get("tenantId").asString()).isEqualTo(tenant.toString());
    assertThat(event.get("channel").asString()).isEqualTo("SYSLOG_TLS");
    assertThat(event.get("trust").asString()).isEqualTo("HIGH");
    assertThat(event.get("syslog").get("host").asString()).isEqualTo("any-host");
    assertThat(event.get("truncated").asBoolean()).isFalse();
    assertThat(admin(tenant).get(Calls.SOURCES + "/" + source).body().get("lastEventAt").isNull())
        .isFalse();
  }

  @ParameterizedTest
  @ValueSource(strings = {"999999999 ", "8193 ", "<34>1 2027-01-01T00:00:00Z a b - - - x"})
  void f09T05_lengthThatIsTooLargeEndsTheConnection(String bytes) throws Exception {
    double before = refused("frame");
    SSLSocket device = connected(context(VELDMARK.device(name)), "TLSv1.3");

    device.getOutputStream().write((new String(frame("good"), UTF_8) + bytes).getBytes(UTF_8));

    assertThat(text(source)).isEqualTo("good");
    assertClosed(device, 5);
    assertThat(refused("frame")).isEqualTo(before + 1);
  }

  @Test
  void f09T10_sameNameUnderTwoAuthoritiesArrivesAtTwoOperators() throws Exception {
    UUID ostrel = operator(false);
    registered(admin(ostrel), VELDMARK);
    JsonNode theirs = proven(admin(ostrel), OSTREL);
    try {
      String theirSource = registeredSource(ostrel, theirs, OSTREL, name);

      connected(context(VELDMARK.device(name)), "TLSv1.3").getOutputStream().write(frame("ours"));
      connected(context(OSTREL.device(name)), "TLSv1.3").getOutputStream().write(frame("theirs"));

      assertThat(text(source)).isEqualTo("ours");
      assertThat(text(theirSource)).isEqualTo("theirs");
      assertThat(records.of(source)).isEmpty();
      assertThat(records.of(theirSource)).isEmpty();
    } finally {
      remove(ostrel, theirs);
    }
  }

  @Test
  void f09T10_strangersGetNoConnection() throws Exception {
    Instant now = Instant.now();
    assertNoConnection(context(TestAuthority.named("Veldmark devices").device(name)));
    assertNoConnection(
        context(
            VELDMARK.issue(
                "/CN=" + name, DEVICE, now.minusSeconds(7_200), now.minusSeconds(3_600))));
    assertNoConnection(context(VELDMARK.issue("/CN=" + name, TestAuthority.SERVER_ONLY)));
    assertNoConnection(context(null));
    assertThat(records.of(source)).isEmpty();
  }

  @Test
  void deviceBehindAnIntermediateIsKnownByItsRoot() throws Exception {
    connected(context(VELDMARK.below("Site").device(name)), "TLSv1.3")
        .getOutputStream()
        .write(frame("from the site"));

    assertThat(text(source)).isEqualTo("from the site");
  }

  @Test
  void unknownNameOfAKnownAuthorityEndsInTheQuarantine() throws Exception {
    String stranger = "X-" + name;
    connected(context(VELDMARK.device(stranger)), "TLSv1.3")
        .getOutputStream()
        .write(frame("who am I"));

    await().atMost(Duration.ofSeconds(5)).until(() -> !quarantined(stranger).isEmpty());
    JsonNode kept = quarantined(stranger).getFirst();
    assertThat(kept.get("channel").asString()).isEqualTo("SYSLOG_TLS");
    assertThat(kept.get("reason").asString()).isEqualTo("UNREGISTERED");
    assertThat(kept.get("address").asString()).isEqualTo(address);
  }

  @Test
  void removedAuthorityClosesItsConnectionsAndResumesNone() throws Exception {
    SSLContext context = context(VELDMARK.device(name));
    SSLSocket device = connected(context, "TLSv1.3");
    device.getOutputStream().write(frame("before"));
    assertThat(text(source)).isEqualTo("before");

    remove(tenant, authority);

    assertClosed(device, 30);
    assertNoConnection(context);
  }

  @Test
  void whoProvesARemovedAuthorityGetsItsLinesAndNobodyElse() throws Exception {
    remove(tenant, authority);
    double before = refused("handshake");
    await()
        .atMost(Duration.ofSeconds(20))
        .ignoreExceptionsInstanceOf(IOException.class)
        .until(
            () -> {
              if (refused("handshake") == before) {
                connect(context(VELDMARK.device(name)), "TLSv1.3").close();
              }
              return refused("handshake") > before;
            });
    UUID next = operator(false);
    JsonNode theirs = proven(admin(next), VELDMARK);
    try {
      await()
          .atMost(Duration.ofSeconds(20))
          .ignoreExceptionsInstanceOf(IOException.class)
          .until(
              () -> {
                try (SSLSocket device = connect(context(VELDMARK.device(name)), "TLSv1.3")) {
                  device.getOutputStream().write(frame("whose am I"));
                  return !quarantined(name).isEmpty();
                }
              });
      assertThat(records.of(source)).isEmpty();

      String theirSource = registeredSource(next, theirs, VELDMARK, name);
      connected(context(VELDMARK.device(name)), "TLSv1.3").getOutputStream().write(frame("theirs"));

      assertThat(text(theirSource)).isEqualTo("theirs");
      assertThat(records.of(source)).isEmpty();
    } finally {
      remove(next, theirs);
    }
  }

  @Test
  void connectionEndsWithTheCertificateOfItsDevice() throws Exception {
    Instant end = Instant.now().plusSeconds(8).truncatedTo(ChronoUnit.SECONDS);
    SSLSocket device =
        connected(
            context(VELDMARK.issue("/CN=" + name, DEVICE, Instant.now().minusSeconds(60), end)),
            "TLSv1.3");
    device.getOutputStream().write(frame("still good"));
    assertThat(text(source)).isEqualTo("still good");

    assertClosed(device, 40);
    assertThat(Instant.now()).isAfterOrEqualTo(end);
  }

  @Test
  void whoSaysNothingIsSentAway() throws Exception {
    double before = refused("handshake");
    Socket silent = new Socket(InetAddress.getLoopbackAddress(), syslog.port());
    open.add(silent);

    assertClosed(silent, 30);
    assertThat(refused("handshake")).isEqualTo(before + 1);
  }

  @Test
  void whoStretchesTheHandshakeIsSentAway() throws Exception {
    Socket slow = new Socket(InetAddress.getLoopbackAddress(), syslog.port());
    open.add(slow);
    OutputStream out = slow.getOutputStream();
    out.write(new byte[] {22, 3, 1, 16, 0});

    await()
        .atMost(Duration.ofSeconds(35))
        .pollInterval(Duration.ofSeconds(1))
        .until(() -> isRefusedBy(out));
  }

  @Test
  void strangersWithoutACertificateCountForTheLimitOfAll() throws Exception {
    await().atMost(Duration.ofSeconds(30)).until(() -> connections() == 0);
    double before = refused("limit");
    for (int number = 0; number < 210; number++) {
      open.add(new Socket(InetAddress.getLoopbackAddress(), syslog.port()));
    }

    await().atMost(Duration.ofSeconds(5)).until(() -> refused("limit") == before + 10);
    assertThat(connections()).isEqualTo(200);
  }

  @Test
  void f09_limitOfConnectionsHoldsForOneOperatorAndForAll() throws Exception {
    UUID ostrel = operator(false);
    JsonNode theirs = proven(admin(ostrel), OSTREL);
    try {
      registeredSource(ostrel, theirs, OSTREL, name);
      double before = refused("limit");
      SSLContext ours = context(VELDMARK.device(name));
      SSLContext their = context(OSTREL.device(name));

      crowd(ours, 150);
      await().atMost(Duration.ofSeconds(30)).until(() -> refused("limit") == before + 50);
      assertThat(connections()).isEqualTo(100);
      crowd(their, 350);
      await()
          .atMost(Duration.ofSeconds(30))
          .until(() -> refused("limit") + refused("handshake") >= before + 300);
      assertThat(connections()).isEqualTo(200);

      closeOpen();
      await().atMost(Duration.ofSeconds(30)).until(() -> connections() == 0);
      connected(ours, "TLSv1.3").getOutputStream().write(frame("room again"));
      assertThat(text(source)).isEqualTo("room again");
    } finally {
      remove(ostrel, theirs);
    }
  }

  private static boolean isRefusedBy(OutputStream out) {
    try {
      out.write(1);
      return false;
    } catch (IOException closed) {
      return true;
    }
  }

  private void closeOpen() throws IOException {
    for (Socket socket : open) {
      socket.close();
    }
    open.clear();
  }

  private void crowd(SSLContext context, int size) throws Exception {
    try (ExecutorService all = Executors.newVirtualThreadPerTaskExecutor()) {
      List<Future<Socket>> tries =
          IntStream.range(0, size)
              .mapToObj(number -> all.submit(() -> (Socket) connect(context, "TLSv1.3")))
              .toList();
      for (Future<Socket> one : tries) {
        try {
          open.add(one.get());
        } catch (ExecutionException refused) {
          assertThat(refused.getCause()).isInstanceOf(IOException.class);
        }
      }
    }
  }

  private String registeredSource(
      UUID operator, JsonNode authority, TestAuthority signer, String commonName) throws Exception {
    String id =
        admin(operator)
            .made(Calls.SOURCES, tls(commonName, authority.get("id").asString(), commonName))
            .get("id")
            .asString();
    SSLContext context = context(signer.device(commonName));
    await()
        .atMost(Duration.ofSeconds(20))
        .ignoreExceptionsInstanceOf(IOException.class)
        .until(
            () -> {
              try (SSLSocket device = connect(context, "TLSv1.3")) {
                device.getOutputStream().write(frame("warm up"));
                return records.of(id).poll(1, TimeUnit.SECONDS) != null;
              }
            });
    TimeUnit.MILLISECONDS.sleep(500);
    records.of(id).clear();
    return id;
  }

  private void remove(UUID operator, JsonNode authority) {
    admin(operator).delete(Calls.AUTHORITIES + "/" + authority.get("id").asString(), "\"2\"");
  }

  private SSLSocket connected(SSLContext context, String protocol) throws IOException {
    SSLSocket socket = connect(context, protocol);
    open.add(socket);
    return socket;
  }

  private SSLSocket connect(SSLContext context, String protocol) throws IOException {
    SSLSocket socket =
        (SSLSocket)
            context
                .getSocketFactory()
                .createSocket(
                    InetAddress.getLoopbackAddress(),
                    syslog.port(),
                    InetAddress.getByName(address),
                    0);
    socket.setEnabledProtocols(new String[] {protocol});
    socket.setSoTimeout(20_000);
    socket.startHandshake();
    return socket;
  }

  private void assertNoConnection(SSLContext context) throws Exception {
    double before = refused("handshake");
    try (SSLSocket device = connect(context, "TLSv1.3")) {
      device.getOutputStream().write(frame("let me in"));
      assertClosed(device, 5);
    } catch (IOException refused) {
      assertThat(refused).isNotInstanceOf(SocketTimeoutException.class);
    }
    await()
        .atMost(Duration.ofSeconds(5))
        .untilAsserted(() -> assertThat(refused("handshake")).isEqualTo(before + 1));
  }

  private static void assertClosed(Socket socket, int seconds) throws IOException {
    socket.setSoTimeout(seconds * 1_000);
    try {
      assertThat(socket.getInputStream().read()).isEqualTo(-1);
    } catch (SocketTimeoutException open) {
      throw new AssertionError("still open after " + seconds + " seconds", open);
    } catch (IOException closed) {
      assertThat(closed).isNotNull();
    }
  }

  private static SSLContext context(Issued device) {
    return SslBundle.of(
            new PemSslStoreBundle(
                device == null
                    ? null
                    : PemSslStoreDetails.forCertificate(device.chain())
                        .withPrivateKey(device.key()),
                PemSslStoreDetails.forCertificate(IntakeServices.SERVER.certificate())))
        .createSslContext();
  }

  private static void write(OutputStream out, byte[] bytes, int from, int to) throws Exception {
    out.write(bytes, from, to - from);
    out.flush();
    TimeUnit.MILLISECONDS.sleep(100);
  }

  private static byte[] frame(String text) {
    String line = "<34>1 2027-01-01T00:00:00Z any-host app - - - " + text;
    return (line.getBytes(UTF_8).length + " " + line).getBytes(UTF_8);
  }

  private String text(String from) throws Exception {
    return Calls.JSON.readTree(next(from).value()).get("syslog").get("text").asString();
  }

  private ConsumerRecord<String, String> next(String from) throws InterruptedException {
    ConsumerRecord<String, String> stored = records.of(from).poll(20, TimeUnit.SECONDS);
    assertThat(stored).as("a record on the topic").isNotNull();
    return stored;
  }

  private double connections() {
    return metrics.get("faultline.intake.tls.connections").gauge().value();
  }

  private double refused(String reason) {
    Counter counter = metrics.find("faultline.intake.tls.refused").tag("reason", reason).counter();
    return counter == null ? 0 : counter.count();
  }
}
