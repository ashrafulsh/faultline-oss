package dev.faultline.intake;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import dev.faultline.platformtest.LocalService;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.JsonNode;

class OverloadIT extends ListenerTest {

  private static final String DEVICE = "127.0.93.98";
  private static final UUID SOCKET = new UUID(0, 1);

  @Autowired private ConfigurableEnvironment environment;

  @Autowired
  @Qualifier("platformDatabase")
  private DataSource platformLogin;

  @TempDir private Path empty;

  private UUID tenant;
  private String host;
  private String source;
  private IntakeProcess intake;

  @BeforeEach
  void registerTheDevice() throws Exception {
    tenant = operator(false);
    assertThat(setRanges(tenant, List.of("127.0.93.96/30")).status()).isEqualTo(200);
    host = "nr-" + UUID.randomUUID().toString().substring(0, 8);
    source = admin(tenant).made(Calls.SOURCES, syslog(host, host, DEVICE)).get("id").asString();
    records.watch(source, value -> {});
  }

  @AfterEach
  void bringEverythingBack() throws InterruptedException {
    LocalService.KAFKA.resume();
    intake.close();
    setRanges(tenant, List.of());
  }

  @Test
  void f10T09_whatTheSystemDropsIsCountedAndToldToEveryOperator() throws Exception {
    int sent = 2_000;
    intake =
        new IntakeProcess(
            environment, platformLogin, Map.of("faultline.receive-buffer-bytes", "4096"));
    intake.start();
    Instant begun = Instant.now();
    long before = droppedByTheSystem();

    intake.hold();
    new Talker(DEVICE, intake.syslogPort, host, 20_000).talk(0, sent);
    TimeUnit.SECONDS.sleep(5);
    intake.goOn();

    await()
        .atMost(Duration.ofSeconds(30))
        .untilAsserted(
            () -> assertThat(sum("received") + droppedByTheSystem() - before).isEqualTo(sent));
    assertThat(droppedByTheSystem() - before).isPositive();
    assertThat(losses())
        .filteredOn(one -> one.get("reason").asString().equals("SOCKET_DROP"))
        .filteredOn(one -> Instant.parse(one.get("to").asString()).isAfter(begun))
        .isNotEmpty()
        .allSatisfy(one -> assertThat(one.get("count").isNull()).isTrue());
  }

  @Test
  void f10T09_aPortWhoseDropsCannotBeSeenStopsTheStart() throws Exception {
    Files.writeString(empty.resolve("udp"), "  sl  local_address\n");
    Files.writeString(empty.resolve("udp6"), "  sl  local_address\n");
    intake =
        new IntakeProcess(
            environment, platformLogin, Map.of("faultline.net-tables", empty.toString()));

    assertThat(intake.startThatFails()).contains("cannot see socket drops");
  }

  @Test
  void f10T10_aFloodOfLongLinesWithoutKafkaNeedsNoMoreMemoryAndEveryLineIsCounted()
      throws Exception {
    intake =
        new IntakeProcess(
            environment, platformLogin, Map.of("faultline.spool.most-bytes", "268435456"));
    intake.start();
    LocalService.KAFKA.pause();

    new Talker(DEVICE, intake.syslogPort, host, 20_000, 8_000).talk(0, 20 * 20_000);
    intake.awaitWrite();
    intake.awaitWrite();

    assertThat(intake.isAlive()).isTrue();
    assertThat(intake.said()).doesNotContain("OutOfMemoryError");
    assertThat(sum("received")).isGreaterThan(20_000);
    assertThat(sum("dropped")).isPositive();
    assertThat(sum("received"))
        .isEqualTo(
            Stream.of("published", "folded", "spooled", "rejected", "dropped")
                .mapToLong(this::sum)
                .sum());
  }

  private long droppedByTheSystem() {
    return JdbcClient.create(platformLogin)
        .sql("select coalesce(sum(dropped), 0) from intake_account_minute where source_id = ?")
        .param(SOCKET)
        .query(Long.class)
        .single();
  }

  private long sum(String bucket) {
    return read("accounting", "&sourceId=" + source).stream()
        .mapToLong(line -> line.get(bucket).asLong())
        .sum();
  }

  private List<JsonNode> losses() {
    return read("losses", "");
  }

  private List<JsonNode> read(String what, String more) {
    Instant minute = Instant.now().truncatedTo(ChronoUnit.MINUTES);
    return admin(tenant)
        .get(
            "/api/intake/v1/%s?from=%s&to=%s%s"
                .formatted(what, minute.minusSeconds(600), minute.plusSeconds(120), more))
        .body()
        .valueStream()
        .toList();
  }
}
