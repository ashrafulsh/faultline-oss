package dev.faultline.intake;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import dev.faultline.intake.adapter.in.udp.SyslogUdpListener;
import dev.faultline.intake.application.AccountStore;
import dev.faultline.intake.application.AccountStore.Entry;
import dev.faultline.intake.application.Accounts;
import dev.faultline.intake.domain.AccountMinute;
import dev.faultline.platformtest.TestIdentity;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.IntStream;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.JsonNode;

class AccountingIT extends ListenerTest {

  private static final String ACCOUNTING = "/api/intake/v1/accounting";
  private static final Instant MINUTE = Instant.parse("2027-01-01T00:00:00Z");
  private static final String DEVICE = "127.0.90.90";

  @Autowired private AccountStore store;
  @Autowired private Accounts accounts;
  @Autowired private SyslogUdpListener syslog;

  @Autowired
  @Qualifier("platformDatabase")
  private DataSource platformLogin;

  @Test
  void countsOfOneMinuteAreAddedAndStayWithTheirOperator() {
    UUID veldmark = operator(false);
    UUID ostrel = operator(false);
    UUID source = UUID.randomUUID();
    AccountMinute ofVeldmark = new AccountMinute(veldmark, source, MINUTE, 9, 2, 3, 1, 1, 2);
    store.add(entry(List.of(ofVeldmark, count(ostrel, UUID.randomUUID(), MINUTE))));
    store.add(entry(List.of(ofVeldmark, count(veldmark, UUID.randomUUID(), MINUTE))));

    JsonNode all = read(veldmark, MINUTE, MINUTE.plusSeconds(60), null);
    JsonNode one = read(veldmark, MINUTE, MINUTE.plusSeconds(60), source);

    assertThat(all).hasSize(1);
    assertThat(numbers(all.get(0))).containsExactly(19L, 5L, 6L, 2L, 2L, 4L);
    assertThat(numbers(one.get(0))).containsExactly(18L, 4L, 6L, 2L, 2L, 4L);
    assertThat(one.get(0).get("minute").asString()).isEqualTo(MINUTE.toString());
    assertThat(one.get(0).get("gap").asBoolean()).isFalse();
    assertThat(read(ostrel, MINUTE, MINUTE.plusSeconds(60), source)).isEmpty();
    assertThat(read(veldmark, MINUTE.plusSeconds(60), MINUTE.plusSeconds(120), null)).isEmpty();
    assertThat(read(veldmark, MINUTE.minusSeconds(60), MINUTE, null)).isEmpty();
  }

  @Test
  void fiftySourcesTakeAsManyStatementsAsOne() {
    UUID tenant = operator(false);
    List<AccountMinute> fifty =
        IntStream.range(0, 50).mapToObj(i -> count(tenant, UUID.randomUUID(), MINUTE)).toList();

    List<String> forOne = trips.during(() -> store.add(entry(fifty.subList(0, 1))));
    List<String> forFifty = trips.during(() -> store.add(entry(fifty)));

    assertThat(forFifty).hasSameSizeAs(forOne).isNotEmpty();
  }

  @Test
  void oldCountsAreRemoved() {
    UUID tenant = operator(false);
    Instant old = Instant.parse("2020-01-01T00:00:00Z");
    store.add(
        entry(
            List.of(
                count(tenant, UUID.randomUUID(), old),
                count(tenant, UUID.randomUUID(), old.plusSeconds(60)))));

    store.removeBefore(old.plusSeconds(60));

    assertThat(rows(tenant, "intake_account_minute")).isEqualTo(1);
  }

  @Test
  void onlyADayIsReadAtOnceAndOnlyWithThePermission() {
    UUID tenant = operator(false);
    refused(admin(tenant).get(path(MINUTE, MINUTE, null)), 422, "validation");
    refused(
        admin(tenant).get(path(MINUTE, MINUTE.plus(Duration.ofDays(1)).plusMillis(1), null)),
        422,
        "validation");
    refused(
        admin(tenant).get(ACCOUNTING + "?from=1969-12-31T23:59:59Z&to=" + MINUTE),
        422,
        "validation");
    refused(admin(tenant).get(ACCOUNTING + "?from=today&to=" + MINUTE), 400, "validation");
    client
        .get()
        .uri(
            ACCOUNTING + "?from={from}&to={to}",
            "2027-01-01T20:04:00+20:04",
            MINUTE.plusSeconds(60))
        .headers(all -> all.setBearerAuth(TestIdentity.shared().staff(tenant, "tenant_admin")))
        .exchange()
        .expectStatus()
        .isOk();
    assertThat(admin(tenant).get(path(MINUTE, MINUTE.plus(Duration.ofDays(1)), null)).status())
        .isEqualTo(200);
    assertThat(
            new Calls(client, TestIdentity.shared().withoutTenant("platform_admin"))
                .get(path(MINUTE, MINUTE.plusSeconds(60), null))
                .status())
        .isEqualTo(403);
  }

  @Test
  void aStormOfEqualLinesIsFoldedAndEveryLineIsCountedOnce() throws Exception {
    UUID tenant = operator(false);
    setRanges(tenant, List.of("127.0.90.88/30"));
    String host = "nr-" + UUID.randomUUID().toString().substring(0, 8);
    UUID source =
        UUID.fromString(
            admin(tenant).made(Calls.SOURCES, syslog(host, host, DEVICE)).get("id").asString());
    await()
        .atMost(Duration.ofSeconds(20))
        .until(
            () -> {
              send(host, "warm up", 1);
              Thread.sleep(200);
              return !records.of(source.toString()).isEmpty();
            });
    Thread.sleep(1_500);
    records.of(source.toString()).clear();
    accounts.flush();
    long before = sum(tenant, source, "received");

    send(host, "link flap", 1_000);

    await()
        .atMost(Duration.ofSeconds(20))
        .untilAsserted(
            () -> {
              accounts.flush();
              assertThat(sum(tenant, source, "received")).isEqualTo(before + 1_000);
              assertThat(open(tenant, source)).isZero();
            });
    assertThat(sum(tenant, source, "folded")).isGreaterThan(0);
    assertThat(sum(tenant, source, "dropped")).isZero();
    await()
        .atMost(Duration.ofSeconds(10))
        .untilAsserted(
            () ->
                assertThat(
                        records.of(source.toString()).stream()
                            .mapToInt(
                                one -> Calls.JSON.readTree(one.value()).get("repeatCount").asInt())
                            .sum())
                    .isEqualTo(1_000));
    setRanges(tenant, List.of());
  }

  @Test
  void whatNobodyRegisteredIsCountedOnTheZeroSource() throws Exception {
    accounts.flush();
    long before = ofNobody();

    send("nobody-" + UUID.randomUUID().toString().substring(0, 8), "hello", 3);

    await()
        .atMost(Duration.ofSeconds(10))
        .untilAsserted(
            () -> {
              accounts.flush();
              assertThat(ofNobody()).isGreaterThanOrEqualTo(before + 3);
            });
  }

  private long ofNobody() {
    return JdbcClient.create(platformLogin)
        .sql(
            """
            select coalesce(sum(rejected), 0) from intake_account_minute
             where source_id = '00000000-0000-0000-0000-000000000000'
            """)
        .query(Long.class)
        .single();
  }

  private void send(String host, String text, int count) throws Exception {
    byte[] line =
        "<187>1 2027-01-01T00:00:00Z %s app - - - %s"
            .formatted(host, text)
            .getBytes(StandardCharsets.UTF_8);
    try (DatagramSocket socket =
        new DatagramSocket(new InetSocketAddress(InetAddress.getByName(DEVICE), 0))) {
      for (int i = 0; i < count; i++) {
        socket.send(
            new DatagramPacket(
                line, line.length, InetAddress.getByName("127.0.0.1"), syslog.port()));
        if (i % 50 == 49) {
          Thread.sleep(5);
        }
      }
    }
  }

  private long open(UUID tenant, UUID source) {
    return sum(tenant, source, "received")
        - sum(tenant, source, "published")
        - sum(tenant, source, "folded")
        - sum(tenant, source, "spooled")
        - sum(tenant, source, "rejected")
        - sum(tenant, source, "dropped");
  }

  private long sum(UUID tenant, UUID source, String bucket) {
    Instant now = Instant.now().truncatedTo(ChronoUnit.MINUTES);
    return read(tenant, now.minusSeconds(600), now.plusSeconds(120), source)
        .valueStream()
        .mapToLong(line -> line.get(bucket).asLong())
        .sum();
  }

  private JsonNode read(UUID tenant, Instant from, Instant to, UUID source) {
    return admin(tenant).get(path(from, to, source)).body();
  }

  private static String path(Instant from, Instant to, UUID source) {
    return ACCOUNTING
        + "?from="
        + from
        + "&to="
        + to
        + (source == null ? "" : "&sourceId=" + source);
  }

  static Entry entry(List<AccountMinute> minutes) {
    return new Entry(UUID.randomUUID(), MINUTE, MINUTE, minutes, List.of(), Map.of(), List.of());
  }

  private static AccountMinute count(UUID tenant, UUID source, Instant minute) {
    return new AccountMinute(tenant, source, minute, 1, 1, 0, 0, 0, 0);
  }

  private static List<Long> numbers(JsonNode line) {
    return List.of("received", "published", "folded", "spooled", "rejected", "dropped").stream()
        .map(name -> line.get(name).asLong())
        .toList();
  }
}
