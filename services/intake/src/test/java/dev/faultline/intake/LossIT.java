package dev.faultline.intake;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import dev.faultline.intake.adapter.in.udp.SyslogUdpListener;
import dev.faultline.intake.application.Accounts;
import dev.faultline.platformtest.LocalService;
import dev.faultline.platformtest.PinnedImages;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.TestPropertySource;
import tools.jackson.databind.JsonNode;

@TestPropertySource(properties = "faultline.spool.most-bytes=1048576")
class LossIT extends ListenerTest {

  private static final String DEVICE = "127.0.91.94";
  private static final int EVENTS = 6_000;

  @Autowired private Accounts accounts;
  @Autowired private SyslogUdpListener syslog;

  @Autowired
  @Qualifier("platformDatabase")
  private DataSource platformLogin;

  @AfterEach
  void bringKafkaBack() {
    LocalService.KAFKA.resume();
  }

  @Test
  void f10T04_whatTheFullSpoolDoesNotTakeIsRecordedAndAnnounced() throws Exception {
    UUID tenant = operator(false);
    setRanges(tenant, List.of("127.0.91.92/30"));
    String host = "nr-" + UUID.randomUUID().toString().substring(0, 8);
    String source =
        admin(tenant).made(Calls.SOURCES, syslog(host, host, DEVICE)).get("id").asString();
    await()
        .atMost(Duration.ofSeconds(20))
        .until(
            () -> {
              new Talker(DEVICE, syslog.port(), host, 2_000).talk(-1, 0);
              return records.of(source).poll(1, TimeUnit.SECONDS) != null;
            });

    LocalService.KAFKA.pause();
    new Talker(DEVICE, syslog.port(), host, 2_000).talk(0, EVENTS);
    TimeUnit.SECONDS.sleep(6);
    LocalService.KAFKA.resume();

    await()
        .atMost(Duration.ofSeconds(40))
        .untilAsserted(
            () -> {
              accounts.flush();
              assertThat(sum(tenant, source, "spooled")).isZero();
              assertThat(sum(tenant, source, "dropped")).isPositive();
              assertThat(sum(tenant, source, "received"))
                  .isGreaterThanOrEqualTo(EVENTS)
                  .isEqualTo(
                      sum(tenant, source, "published")
                          + sum(tenant, source, "folded")
                          + sum(tenant, source, "dropped"));
            });
    List<JsonNode> losses = losses(tenant);
    assertThat(losses)
        .isNotEmpty()
        .allSatisfy(one -> assertThat(one.get("reason").asString()).isEqualTo("SPOOL_FULL"));
    assertThat(losses.stream().mapToLong(one -> one.get("count").asLong()).sum())
        .isEqualTo(sum(tenant, source, "dropped"));
    assertThat(internal(source)).isEmpty();

    letTheMinutePass(tenant);

    await().atMost(Duration.ofSeconds(20)).until(() -> internal(source).size() == losses.size());
    TimeUnit.SECONDS.sleep(11);
    List<JsonNode> events = internal(source);
    assertThat(events).hasSameSizeAs(losses);
    assertThat(events)
        .extracting(event -> event.get("messageId").asString())
        .containsExactlyInAnyOrderElementsOf(
            losses.stream().map(one -> one.get("id").asString()).toList());
    assertThat(
            events.stream().mapToLong(event -> event.get("internal").get("count").asLong()).sum())
        .isEqualTo(sum(tenant, source, "dropped"));
    JsonNode schema =
        Calls.JSON
            .readTree(
                PinnedImages.REPOSITORY
                    .resolve("contracts/events/intake.raw-event.v4.schema.json")
                    .toFile())
            .get("properties");
    assertThat(events.getFirst().propertyNames())
        .containsExactlyInAnyOrderElementsOf(schema.propertyNames());
    assertThat(events.getFirst().get("internal").propertyNames())
        .containsExactlyInAnyOrderElementsOf(
            schema.get("internal").get("properties").propertyNames());
    assertThat(events.getFirst().get("internal").get("type").asString())
        .isEqualTo("faultline.intake.loss");
    setRanges(tenant, List.of());
  }

  private void letTheMinutePass(UUID tenant) {
    JdbcClient.create(platformLogin)
        .sql("update loss_record set minute = minute - interval '3 minutes' where tenant_id = ?")
        .param(tenant)
        .update();
  }

  private List<JsonNode> internal(String source) {
    return records.of(source).stream()
        .map(ConsumerRecord::value)
        .map(Calls.JSON::readTree)
        .filter(event -> event.get("channel").asString().equals("INTERNAL"))
        .toList();
  }

  private List<JsonNode> losses(UUID tenant) {
    return admin(tenant)
        .get("/api/intake/v1/losses?from=%s&to=%s".formatted(from(), to()))
        .body()
        .valueStream()
        .filter(one -> !one.get("count").isNull())
        .toList();
  }

  private long sum(UUID tenant, String source, String bucket) {
    return admin(tenant)
        .get("/api/intake/v1/accounting?from=%s&to=%s&sourceId=%s".formatted(from(), to(), source))
        .body()
        .valueStream()
        .mapToLong(line -> line.get(bucket).asLong())
        .sum();
  }

  private static Instant from() {
    return Instant.now().truncatedTo(ChronoUnit.MINUTES).minusSeconds(600);
  }

  private static Instant to() {
    return Instant.now().truncatedTo(ChronoUnit.MINUTES).plusSeconds(120);
  }
}
