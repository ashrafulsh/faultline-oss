package dev.faultline.intake;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import dev.faultline.intake.adapter.in.udp.SyslogUdpListener;
import dev.faultline.intake.application.AccountStore;
import dev.faultline.intake.application.SourceStateStore;
import dev.faultline.intake.application.SourceStateStore.Change;
import dev.faultline.intake.application.SourceStateStore.Heard;
import dev.faultline.intake.domain.Loss;
import dev.faultline.intake.domain.SocketLoss;
import dev.faultline.intake.domain.SourceState.Word;
import dev.faultline.platform.tenancy.TenantContext;
import dev.faultline.platformtest.LocalService;
import dev.faultline.platformtest.PinnedImages;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;
import org.apache.kafka.common.config.SaslConfigs;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.kafka.annotation.KafkaListener;
import tools.jackson.databind.JsonNode;

@Import(SilentSourcesIT.Watching.class)
class SilentSourcesIT extends ListenerTest {

  private static final String DEVICE = "127.0.94.98";
  private static final int INTERVAL = 30;

  static final class LaterClock extends Clock {
    private volatile Duration later = Duration.ZERO;

    void advance(Duration more) {
      later = later.plus(more);
    }

    @Override
    public ZoneId getZone() {
      return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zone) {
      throw new UnsupportedOperationException();
    }

    @Override
    public Instant instant() {
      return Instant.now().plus(later);
    }
  }

  static class News {

    private final Map<String, BlockingQueue<JsonNode>> perSource = new ConcurrentHashMap<>();

    @KafkaListener(
        topics = "intake.source-status.v1",
        groupId = "fault-sources",
        properties = "sasl.jaas.config=#{__listener.loginOfFault()}")
    void take(String value) {
      JsonNode event = Calls.JSON.readTree(value);
      of(event.get("sourceId").asString()).add(event);
    }

    public String loginOfFault() {
      return LocalService.kafka().loginOf("fault").get(SaslConfigs.SASL_JAAS_CONFIG).toString();
    }

    BlockingQueue<JsonNode> of(String source) {
      return perSource.computeIfAbsent(source, first -> new LinkedBlockingQueue<>());
    }
  }

  @TestConfiguration(proxyBeanMethods = false)
  static class Watching {

    @Bean
    LaterClock clock() {
      return new LaterClock();
    }

    @Bean
    News news() {
      return new News();
    }
  }

  @Autowired private LaterClock clock;
  @Autowired private News news;
  @Autowired private SyslogUdpListener syslog;
  @Autowired private SourceStateStore states;
  @Autowired private AccountStore accounts;

  private UUID tenant;
  private String host;
  private String source;

  @BeforeEach
  void registerTheDevice() {
    tenant = operator(false);
    assertThat(setRanges(tenant, List.of("127.0.94.96/30")).status()).isEqualTo(200);
    host = "nr-" + UUID.randomUUID().toString().substring(0, 8);
    source =
        admin(tenant)
            .made(
                Calls.SOURCES,
                with(syslog(host, host, DEVICE), Map.of("expectedIntervalSeconds", INTERVAL)))
            .get("id")
            .asString();
  }

  @AfterEach
  void closeTheRange() {
    setRanges(tenant, List.of());
  }

  @Test
  void f10T07_aSourceIsSilentAfterThreeIntervalsAndBackAfterOneEvent() throws Exception {
    assertThat(status().get("state").asString()).isEqualTo("UNKNOWN");
    speak();
    JsonNode up = next();
    assertThat(up.get("state").asString()).isEqualTo("UP");
    assertThat(up.get("lossSince").isNull()).isTrue();
    assertThat(up.propertyNames()).containsExactlyInAnyOrderElementsOf(fieldsOfTheContract());

    clock.advance(Duration.ofSeconds(2 * INTERVAL));
    assertThat(news.of(source).poll(7, TimeUnit.SECONDS)).isNull();
    lose(3);
    clock.advance(Duration.ofSeconds(INTERVAL));
    JsonNode silent = next();
    assertThat(silent.get("state").asString()).isEqualTo("SILENT");
    assertThat(silent.get("lastSeenAt").asString()).isEqualTo(up.get("lastSeenAt").asString());
    assertThat(silent.get("lossSince").get("count").asInt()).isEqualTo(3);
    assertThat(status().get("state").asString()).isEqualTo("SILENT");
    assertThat(admin(tenant).get("/api/intake/v1/silent-sources").body())
        .singleElement()
        .satisfies(
            one -> {
              assertThat(one.get("name").asString()).isEqualTo(host);
              assertThat(one.get("lastSeenAt").asString())
                  .isEqualTo(up.get("lastSeenAt").asString());
            });
    assertThat(status().get("since").asString()).isEqualTo(silent.get("since").asString());

    speak();
    assertThat(next().get("state").asString()).isEqualTo("UP");
    assertThat(admin(tenant).get("/api/intake/v1/silent-sources").body()).isEmpty();
  }

  @Test
  void aSourceThatIsSwitchedOffAndRemovedIsWatchedNoLonger() throws Exception {
    speak();
    assertThat(next().get("state").asString()).isEqualTo("UP");
    Calls admin = admin(tenant);
    String path = Calls.SOURCES + "/" + source;
    admin.put(
        path,
        admin.get(path).tag(),
        with(
            syslog(host, host, DEVICE),
            Map.of("expectedIntervalSeconds", INTERVAL, "enabled", false)));
    assertThat(next().get("state").asString()).isEqualTo("UNKNOWN");

    admin.delete(path, admin.get(path).tag());

    assertThat(next().get("state").asString()).isEqualTo("UNKNOWN");
    refused(admin.get(path + "/status"), 404, "source-not-found");
    assertThat(rows(tenant, "source_status")).isZero();
  }

  @Test
  void onlyWhoSendsHeartbeatsIsExpectedWithoutAnInterval() {
    String quiet = without();
    String beating = without();
    Instant longAgo = clock.instant().minus(Duration.ofDays(1));
    touch(quiet);
    touch(beating);
    states.heard(
        List.of(
            new Heard(UUID.fromString(quiet), tenant, longAgo, false),
            new Heard(UUID.fromString(beating), tenant, longAgo, true)));
    states.heard(List.of(new Heard(UUID.fromString(beating), tenant, longAgo, false)));

    List<Change> due = states.due(clock.instant(), longAgo, 100_000);

    assertThat(due)
        .filteredOn(one -> one.tenant().equals(tenant))
        .filteredOn(one -> one.state() == Word.SILENT)
        .extracting(one -> one.source().toString())
        .containsExactly(beating);
    assertThat(states.due(clock.instant(), clock.instant().minusSeconds(2_699), 100_000))
        .as("nobody is silent before the service has listened for three intervals")
        .extracting(one -> one.source().toString())
        .doesNotContain(beating);
  }

  @Test
  void oneLossWithoutANumberLeavesTheWholeCountUnknown() {
    lose(3);
    Change silent =
        new Change(
            UUID.fromString(source),
            tenant,
            null,
            Word.SILENT,
            false,
            null,
            clock.instant().minus(Duration.ofDays(3)));
    assertThat(lossesOf(silent).count()).isEqualTo(3);
    Instant before = clock.instant().minus(Duration.ofDays(2)).truncatedTo(ChronoUnit.MICROS);
    accounts.add(
        new AccountStore.Entry(
            UUID.randomUUID(),
            before,
            before,
            List.of(),
            List.of(),
            Map.of(),
            List.of(
                new SocketLoss(
                    before.truncatedTo(ChronoUnit.MINUTES), before.minusSeconds(1), before))));

    assertThat(lossesOf(silent).count()).isNull();
  }

  private SourceStateStore.LossSince lossesOf(Change change) {
    List<SourceStateStore.LossSince> found = new ArrayList<>();
    TenantContext.run(tenant, () -> found.addAll(states.losses(List.of(change)).values()));
    return found.getFirst();
  }

  @Test
  void fiftyChangesTakeAsManyStatementsAsOne() {
    List<Change> fifty =
        IntStream.range(0, 50)
            .mapToObj(
                i ->
                    new Change(
                        UUID.randomUUID(), tenant, null, Word.SILENT, false, null, clock.instant()))
            .toList();

    List<String> forOne = trips.during(() -> change(fifty.subList(0, 1)));
    List<String> forFifty = trips.during(() -> change(fifty));

    assertThat(forFifty).hasSameSizeAs(forOne).isNotEmpty();
  }

  private void change(List<Change> changes) {
    TenantContext.run(
        tenant,
        () -> {
          states.losses(changes);
          states.store(changes, clock.instant());
        });
  }

  private String without() {
    String name = "nr-" + UUID.randomUUID().toString().substring(0, 8);
    return admin(tenant)
        .made(Calls.SOURCES, syslog(name, name, "127.0.94.97"))
        .get("id")
        .asString();
  }

  private void touch(String which) {
    TenantContext.run(
        tenant,
        () ->
            transactions.executeWithoutResult(
                begun ->
                    database
                        .sql(
                            """
                            update event_source set updated_at = now() - interval '1 day'
                             where id = ?::uuid
                            """)
                        .param(which)
                        .update()));
  }

  private void lose(int count) {
    Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
    accounts.add(
        new AccountStore.Entry(
            UUID.randomUUID(),
            now,
            now,
            List.of(),
            List.of(
                new Loss(
                    tenant,
                    UUID.fromString(source),
                    null,
                    now.truncatedTo(ChronoUnit.MINUTES),
                    Loss.Reason.QUEUE_FULL,
                    now,
                    now,
                    count)),
            Map.of(),
            List.of()));
  }

  private void speak() throws Exception {
    await()
        .atMost(Duration.ofSeconds(15))
        .pollInterval(Duration.ofSeconds(1))
        .until(
            () -> {
              new Talker(DEVICE, syslog.port(), host, 1).talk(0, 1);
              return records.of(source).poll(1, TimeUnit.SECONDS) != null;
            });
  }

  private JsonNode next() throws InterruptedException {
    JsonNode event = news.of(source).poll(20, TimeUnit.SECONDS);
    assertThat(event).as("news of source " + source).isNotNull();
    return event;
  }

  private JsonNode status() {
    return admin(tenant).get(Calls.SOURCES + "/" + source + "/status").body();
  }

  private static List<String> fieldsOfTheContract() {
    return List.copyOf(
        Calls.JSON
            .readTree(
                PinnedImages.REPOSITORY
                    .resolve("contracts/events/intake.source-status.v1.schema.json")
                    .toFile())
            .get("properties")
            .propertyNames());
  }
}
