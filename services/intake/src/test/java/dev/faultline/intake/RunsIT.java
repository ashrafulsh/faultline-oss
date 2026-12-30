package dev.faultline.intake;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.faultline.intake.application.AccountStore;
import dev.faultline.intake.application.AccountStore.Entry;
import dev.faultline.intake.application.LossNews;
import dev.faultline.intake.application.LossNews.Unannounced;
import dev.faultline.intake.application.RunStore;
import dev.faultline.intake.application.SpoolPosition;
import dev.faultline.intake.domain.AccountMinute;
import dev.faultline.intake.domain.Loss;
import dev.faultline.intake.domain.SocketLoss;
import dev.faultline.platform.tenancy.Tenant;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.IntStream;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.JsonNode;

class RunsIT extends RegistryTest {

  private static final Instant MINUTE = Instant.parse("2027-02-01T10:00:00Z");
  private static final Instant END = MINUTE.plusSeconds(3_600);

  @Autowired private RunStore runs;
  @Autowired private AccountStore accounts;
  @Autowired private LossNews news;

  @Autowired
  @Qualifier("platformDatabase")
  private DataSource platformLogin;

  private final String instance = "test-" + UUID.randomUUID();

  @Test
  void theFirstRunHasNoGap() {
    UUID tenant = operator(false);

    begin(MINUTE);

    assertThat(gaps(tenant)).isEmpty();
  }

  @Test
  void theNextRunSaysFromWhenEventsMayBeMissing() {
    UUID active = operator(false);
    UUID suspended = UUID.randomUUID();
    tenants.learn(
        new Tenant(
            suspended,
            "t-" + suspended.toString().substring(0, 13),
            "Demo",
            "UTC",
            Tenant.Status.SUSPENDED),
        "{}",
        1);
    UUID source = UUID.randomUUID();
    UUID first = begin(MINUTE);
    accounts.add(
        new Entry(
            first,
            MINUTE.plusSeconds(130),
            MINUTE.plusSeconds(125),
            List.of(
                minute(active, source, 1), minute(active, source, 2), minute(active, source, 3)),
            List.of(),
            Map.of(),
            List.of()));

    UUID second = begin(MINUTE.plusSeconds(200));

    assertThat(gaps(active))
        .singleElement()
        .satisfies(
            gap -> {
              assertThat(gap.get("from").asString()).isEqualTo(MINUTE.plusSeconds(125).toString());
              assertThat(gap.get("to").asString()).isEqualTo(MINUTE.plusSeconds(200).toString());
              assertThat(gap.get("count").isNull()).isTrue();
              assertThat(gap.get("sourceId").isNull()).isTrue();
            });
    assertThat(
            JdbcClient.create(platformLogin)
                .sql(
                    """
                    select count(*) from loss_record
                     where tenant_id = ? and reason = 'RESTART_GAP' and from_at = ?
                    """)
                .param(suspended)
                .param(Timestamp.from(MINUTE.plusSeconds(125)))
                .query(Integer.class)
                .single())
        .isZero();
    assertThat(gapMarks(active, source)).containsExactly(false, true, true);

    UUID other = UUID.randomUUID();
    accounts.add(
        new Entry(
            second,
            MINUTE.plusSeconds(260),
            MINUTE.plusSeconds(255),
            List.of(minute(active, other, 3), minute(active, other, 4)),
            List.of(),
            Map.of(),
            List.of()));
    assertThat(gapMarks(active, other)).containsExactly(true, false);
  }

  @Test
  void thePositionIsStoredWithTheCountsOfItsRunOnly() {
    UUID run = begin(MINUTE);
    assertThat(runs.positions(instance)).isEmpty();

    accounts.add(at(run, Map.of("common", new SpoolPosition(3, 70))));
    accounts.add(at(run, Map.of()));
    accounts.add(
        at(run, Map.of("common", new SpoolPosition(3, 90), "one", new SpoolPosition(0, 10))));

    assertThat(runs.positions(instance))
        .isEqualTo(Map.of("common", new SpoolPosition(3, 90), "one", new SpoolPosition(0, 10)));
    assertThatThrownBy(
            () -> accounts.add(at(UUID.randomUUID(), Map.of("common", new SpoolPosition(4, 0)))))
        .isInstanceOf(DataAccessException.class);
  }

  @Test
  void spooledEventsAreTakenBackWhenTheyArePublished() {
    UUID tenant = operator(false);
    UUID source = UUID.randomUUID();
    accounts.add(
        AccountingIT.entry(List.of(new AccountMinute(tenant, source, MINUTE, 5, 0, 0, 5, 0, 0))));

    accounts.add(
        AccountingIT.entry(List.of(new AccountMinute(tenant, source, MINUTE, 0, 5, 0, -5, 0, 0))));

    JsonNode line =
        admin(tenant).get("/api/intake/v1/accounting?from=" + MINUTE + "&to=" + END).body().get(0);
    assertThat(line.get("spooled").asLong()).isZero();
    assertThat(line.get("published").asLong()).isEqualTo(5);
  }

  @Test
  void lossesOfOneSourceMinuteAndReasonAreOneRecordOfTheirOperator() {
    UUID veldmark = operator(false);
    UUID ostrel = operator(false);
    UUID source = UUID.randomUUID();
    lose(
        List.of(
            loss(veldmark, source, Loss.Reason.SPOOL_FULL, 10, 3),
            loss(veldmark, source, Loss.Reason.QUEUE_FULL, 10, 1),
            loss(ostrel, UUID.randomUUID(), Loss.Reason.SPOOL_FULL, 10, 9)));
    lose(List.of(loss(veldmark, source, Loss.Reason.SPOOL_FULL, 5, 4)));

    List<JsonNode> own = losses(veldmark).valueStream().toList();

    assertThat(own).hasSize(2);
    JsonNode full =
        own.stream()
            .filter(one -> one.get("reason").asString().equals("SPOOL_FULL"))
            .findFirst()
            .orElseThrow();
    assertThat(full.get("count").asLong()).isEqualTo(7);
    assertThat(full.get("from").asString()).isEqualTo(MINUTE.plusSeconds(5).toString());
    assertThat(full.get("to").asString()).isEqualTo(MINUTE.plusSeconds(11).toString());
    assertThat(full.get("sourceId").asString()).isEqualTo(source.toString());
    refused(
        admin(veldmark).get("/api/intake/v1/losses?from=" + END + "&to=" + MINUTE),
        422,
        "validation");
  }

  @Test
  void f10T09_dropsOfTheSystemMayConcernEveryActiveOperator() {
    UUID tenant = operator(false);
    Instant from = MINUTE.plusSeconds(20);
    accounts.add(dropped(new SocketLoss(MINUTE, from, from.plusSeconds(1))));
    accounts.add(dropped(new SocketLoss(MINUTE, from.minusSeconds(9), from)));

    assertThat(losses(tenant).valueStream())
        .singleElement()
        .satisfies(
            one -> {
              assertThat(one.get("reason").asString()).isEqualTo("SOCKET_DROP");
              assertThat(one.get("sourceId").isNull()).isTrue();
              assertThat(one.get("count").isNull()).isTrue();
              assertThat(one.get("from").asString()).isEqualTo(from.minusSeconds(9).toString());
              assertThat(one.get("to").asString()).isEqualTo(from.plusSeconds(1).toString());
            });
  }

  private static Entry dropped(SocketLoss loss) {
    return new Entry(
        UUID.randomUUID(), MINUTE, MINUTE, List.of(), List.of(), Map.of(), List.of(loss));
  }

  @Test
  void onlyThePlatformSeesWhatBelongsToNobodyAndTheDisk() {
    Instant minute = Instant.parse("2027-01-02T00:00:00Z");
    accounts.add(
        AccountingIT.entry(
            List.of(
                new AccountMinute(new UUID(0, 0), new UUID(0, 0), minute, 10, 0, 0, 0, 7, 3),
                new AccountMinute(new UUID(0, 0), new UUID(0, 1), minute, 5, 0, 0, 0, 0, 5))));
    String path =
        "/api/intake/v1/unowned-messages?from=" + minute + "&to=" + minute.plusSeconds(60);

    JsonNode seen = platform().get(path).body();

    assertThat(seen.get("minutes"))
        .singleElement()
        .satisfies(
            one -> {
              assertThat(one.get("unregistered").asLong()).isEqualTo(7);
              assertThat(one.get("damaged").asLong()).isEqualTo(3);
              assertThat(one.get("droppedByTheSystem").asLong()).isEqualTo(5);
            });
    assertThat(seen.get("spool").get("mostBytes").asLong()).isPositive();
    refused(admin(operator(false)).get(path), 403, "permission-denied");
  }

  @Test
  void aLossThatGrowsWhileItIsAnnouncedIsAnnouncedAgain() {
    UUID tenant = operator(false);
    UUID source = UUID.randomUUID();
    lose(List.of(loss(tenant, source, Loss.Reason.SPOOL_FULL, 10, 3)));
    List<Unannounced> onTheirWay = unannounced(tenant);
    lose(List.of(loss(tenant, source, Loss.Reason.SPOOL_FULL, 20, 4)));

    news.announced(onTheirWay);

    List<Unannounced> grown = unannounced(tenant);
    assertThat(grown).singleElement().extracting(one -> one.loss().count()).isEqualTo(7L);
    news.announced(grown);
    assertThat(unannounced(tenant)).isEmpty();
  }

  @Test
  void fiftyLossesTakeAsManyStatementsAsOne() {
    UUID tenant = operator(false);
    List<Loss> fifty =
        IntStream.range(0, 50)
            .mapToObj(i -> loss(tenant, UUID.randomUUID(), Loss.Reason.SPOOL_FULL, 1, 1))
            .toList();

    List<String> forOne = trips.during(() -> lose(fifty.subList(0, 1)));
    List<String> forFifty = trips.during(() -> lose(fifty));

    assertThat(forFifty).hasSameSizeAs(forOne).isNotEmpty();
  }

  private List<Unannounced> unannounced(UUID tenant) {
    return news.unannounced(END, Integer.MAX_VALUE).stream()
        .filter(one -> one.loss().tenant().equals(tenant))
        .toList();
  }

  private UUID begin(Instant listening) {
    UUID run = UUID.randomUUID();
    runs.begin(run, instance, listening.minusSeconds(3), listening);
    return run;
  }

  private static Entry at(UUID run, Map<String, SpoolPosition> positions) {
    return new Entry(run, MINUTE, MINUTE, List.of(), List.of(), positions, List.of());
  }

  private void lose(List<Loss> losses) {
    accounts.add(
        new Entry(UUID.randomUUID(), MINUTE, MINUTE, List.of(), losses, Map.of(), List.of()));
  }

  private static Loss loss(UUID tenant, UUID source, Loss.Reason reason, int second, long count) {
    Instant from = MINUTE.plusSeconds(second);
    return new Loss(tenant, source, null, MINUTE, reason, from, from.plusSeconds(1), count);
  }

  private static AccountMinute minute(UUID tenant, UUID source, int after) {
    return new AccountMinute(tenant, source, MINUTE.plusSeconds(60L * after), 1, 1, 0, 0, 0, 0);
  }

  private List<Boolean> gapMarks(UUID tenant, UUID source) {
    return admin(tenant)
        .get("/api/intake/v1/accounting?from=%s&to=%s&sourceId=%s".formatted(MINUTE, END, source))
        .body()
        .valueStream()
        .map(line -> line.get("gap").asBoolean())
        .toList();
  }

  private List<JsonNode> gaps(UUID tenant) {
    return losses(tenant)
        .valueStream()
        .filter(one -> one.get("reason").asString().equals("RESTART_GAP"))
        .toList();
  }

  private JsonNode losses(UUID tenant) {
    return admin(tenant).get("/api/intake/v1/losses?from=" + MINUTE + "&to=" + END).body();
  }
}
