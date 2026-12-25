package dev.faultline.platform.audit;

import static dev.faultline.platformtest.TestIdentity.OSTREL;
import static dev.faultline.platformtest.TestIdentity.VELDMARK;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import dev.faultline.platform.audit.AuditEntries.Filter;
import dev.faultline.platform.audit.AuditEntries.Verdict;
import dev.faultline.platform.tenancy.ProbeServices;
import dev.faultline.platform.tenancy.Tenant;
import dev.faultline.platform.tenancy.TenantContext;
import dev.faultline.platformtest.LocalService;
import dev.faultline.platformtest.RoundTrips;
import dev.faultline.platformtest.TestIdentity;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Metrics;
import java.io.IOException;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.stream.IntStream;
import java.util.stream.LongStream;
import java.util.stream.Stream;
import javax.sql.DataSource;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureRestTestClient;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.web.servlet.client.EntityExchangeResult;
import org.springframework.test.web.servlet.client.RestTestClient;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.ErrorResponseException;
import org.testcontainers.containers.Container.ExecResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@AutoConfigureRestTestClient
@ContextConfiguration(initializers = ProbeServices.class)
@Import(RoundTrips.class)
class AuditIT {

  private static final String PATH = "/api/fault/v1/audit-events";
  private static final TestIdentity PEOPLE = TestIdentity.shared();
  private static final Duration PATIENCE = Duration.ofSeconds(60);
  private static final Filter ALL =
      new Filter(Instant.EPOCH, Instant.parse("9999-01-01T00:00:00Z"), null, null, null);
  private static final String NOT_ALLOWED = "42501";

  private record Marked(String name, @Sensitive String phrase) {}

  @Autowired private Audit audit;
  @Autowired private JdbcClient database;
  @Autowired private RoundTrips trips;
  @Autowired private TransactionTemplate transaction;
  @Autowired private Clock clock;
  @Autowired private RestTestClient client;

  @Value("${spring.datasource.url}")
  private String url;

  @Value("${postgres_fault_seal}")
  private String sealPassword;

  @Test
  void f04T02_entriesOfManyThreadsGetNumbersWithoutAGap() throws Exception {
    UUID tenant = UUID.randomUUID();
    List<Runnable> writers =
        IntStream.range(0, 8)
            .<Runnable>mapToObj(
                writer ->
                    () ->
                        IntStream.range(0, writer < 4 ? 63 : 62)
                            .forEach(number -> note(tenant, "n-" + writer + "-" + number)))
            .toList();
    together(writers);

    awaitSealed(tenant, 500);
    assertThat(numbers(tenant)).containsExactlyElementsOf(upTo(500));
    assertThat(verify(tenant)).isEqualTo(new Verdict(true, 500, null, 0, null));
  }

  @Test
  void f04T02_entryOfAPlatformAdministratorIsSealedAndVerified() {
    String object = fresh();
    audit.recordAlone(Tenant.PLATFORM, "tenant.created", "tenant", object, Map.of("slug", "x"));
    await().atMost(PATIENCE).until(() -> sealed(Tenant.PLATFORM, object) == 1);

    JsonNode answer = json(verifyOverHttp(PEOPLE.withoutTenant("platform_admin"), null));
    assertThat(answer.get("ok").asBoolean()).isTrue();
    assertThat(answer.get("checked").asLong()).isPositive();
    assertThat(answer.get("firstBadSeq").isNull()).isTrue();
  }

  @Test
  void f04T03_changedAndDeletedEntriesAreNamed() {
    UUID tenant = filled(210);

    asSuperuser(
        "update audit_event set after = '{\"number\": 7}' where seq = 100 and tenant_id = '%s'"
            .formatted(tenant));
    assertThat(verify(tenant)).isEqualTo(new Verdict(false, 99, 100L, 0, null));

    UUID other = filled(210);
    asSuperuser("delete from audit_event where seq = 200 and tenant_id = '%s'".formatted(other));
    assertThat(verify(other)).isEqualTo(new Verdict(false, 199, 201L, 0, null));

    UUID third = filled(5);
    asSuperuser("delete from audit_event where seq > 3 and tenant_id = '%s'".formatted(third));
    assertThat(verify(third)).isEqualTo(new Verdict(false, 3, 4L, 0, null));
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "id = gen_random_uuid()",
        "at = at + interval '1 microsecond'",
        "at = (to_char(at at time zone 'UTC', 'YYYY-MM-DD HH24:MI:SS.US') || '+00 BC')::timestamptz",
        "actor_id = 'someone'",
        "actor_name = 'someone'",
        "actor_ip = '192.0.2.1'",
        "action = 'something'",
        "object_type = 'something'",
        "object_id = 'something'",
        "before = 'null'",
        "before = '{\"number\": null}'",
        "after = null",
        "reason = 'none'",
        "trace_id = 'none'"
      })
  void f04T03_everyColumnIsPartOfTheChain(String change) {
    UUID tenant = filled(3);
    asSuperuser(
        "update audit_event set %s where seq = 2 and tenant_id = '%s'".formatted(change, tenant));
    assertThat(verify(tenant).firstBadSeq()).isEqualTo(2);
  }

  @Test
  void f04T03_entryMovedToAnotherTenantIsNoticedAtBothPlaces() {
    UUID from = filled(3);
    UUID to = filled(1);
    asSuperuser(
        "update audit_event set tenant_id = '%s' where seq = 2 and tenant_id = '%s'"
            .formatted(to, from));
    assertThat(verify(from).firstBadSeq()).isEqualTo(3);
    assertThat(verify(to).firstBadSeq()).isEqualTo(2);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "update audit_event set after = null",
        "update audit_event set seq = null, prev_hash = null, hash = null",
        "delete from audit_event",
        "insert into audit_event (id, tenant_id, at, action, object_type, object_id, seq)"
            + " values (gen_random_uuid(), '11111111-1111-7111-8111-111111111111', now(), 'a', 'b', 'c', 1)",
        "update audit_seal set last_seq = 0",
        "delete from audit_seal"
      })
  void f04T03_serviceMayOnlyAddAndRead(String statement) {
    assertThatThrownBy(() -> in(VELDMARK, () -> database.sql(statement).update()))
        .rootCause()
        .isInstanceOfSatisfying(
            SQLException.class,
            refused -> assertThat(refused.getSQLState()).isEqualTo(NOT_ALLOWED));
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "update audit_event set after = null where tenant_id = '%s'",
        "update audit_event set hash = 'x', prev_hash = 'x' where tenant_id = '%s'",
        "insert into audit_event (id, tenant_id, at, action, object_type, object_id)"
            + " values (gen_random_uuid(), '%s', now(), 'a', 'b', 'c')",
        "delete from audit_event where tenant_id = '%s'",
        "select * from outbox_event where '%s' = ''"
      })
  void f04T03_sealIsSetOnceAndNothingElse(String statement) throws SQLException {
    UUID tenant = filled(1);
    try (Connection sealer = DriverManager.getConnection(url, "fault_seal", sealPassword);
        Statement work = sealer.createStatement()) {
      assertThatThrownBy(() -> work.execute(statement.formatted(tenant)))
          .isInstanceOfSatisfying(
              SQLException.class,
              refused -> assertThat(refused.getSQLState()).isEqualTo(NOT_ALLOWED));
    }
  }

  @Test
  void twoSealersAtOnceMakeOneChain() throws Exception {
    UUID tenant = UUID.randomUUID();
    Sealer one = anotherSealer(sealLogin());
    Sealer two = anotherSealer(sealLogin());
    together(
        List.of(
            () -> IntStream.range(0, 300).forEach(number -> note(tenant, "n-" + number)),
            () -> IntStream.range(0, 40).forEach(turn -> one.sealAll()),
            () -> IntStream.range(0, 40).forEach(turn -> two.sealAll())));

    awaitSealed(tenant, 300);
    assertThat(numbers(tenant)).containsExactlyElementsOf(upTo(300));
    assertThat(verify(tenant).ok()).isTrue();
  }

  @Test
  void clockThatJumpsBackLeavesTheChainWhole() {
    UUID tenant = filled(3);
    Audit early = new Audit(database, transaction, Clock.offset(clock, Duration.ofHours(-1)));
    early.recordAlone(tenant, "probe.noted", "probe", "early", null);

    awaitSealed(tenant, 4);
    assertThat(verify(tenant)).isEqualTo(new Verdict(true, 4, null, 0, null));
  }

  @Test
  void tenThousandEntriesAtOnceAreSealedAndCanBeExported() {
    String action = "bulk." + fresh();
    in(
        VELDMARK,
        () -> {
          IntStream.range(0, 10_000)
              .forEach(number -> audit.record(action, "probe", "n-" + number, null, null, null));
          return null;
        });
    await()
        .atMost(PATIENCE)
        .until(() -> count(VELDMARK, "action = '" + action + "' and seq is null") == 0);
    assertThat(wholeVerdict(VELDMARK, clock).ok()).isTrue();

    String auditor = PEOPLE.staff(VELDMARK, "auditor");
    String table = get("/export?action=" + action, auditor).getResponseBody();
    assertThat(table.lines()).hasSize(10_001);

    audit.recordAlone(VELDMARK, action, "probe", "one more", null);
    refused(get("/export?action=" + action, auditor), 422, "export-too-large");
  }

  @Test
  void longChainIsVerifiedInSeveralAnswers() {
    UUID tenant = filled(2_500);
    Clock hasty =
        new Clock() {
          private Instant now = clock.instant();

          @Override
          public Instant instant() {
            now = now.plusSeconds(3);
            return now;
          }

          @Override
          public ZoneId getZone() {
            return clock.getZone();
          }

          @Override
          public Clock withZone(ZoneId zone) {
            return this;
          }
        };
    AuditEntries entries = new AuditEntries(database, transaction, hasty);
    Verdict first = TenantContext.call(tenant, () -> entries.verify(0));
    assertThat(first.next()).isEqualTo(1_000);
    assertThat(wholeVerdict(tenant, hasty)).isEqualTo(new Verdict(true, 2_500, null, 0, null));

    asSuperuser(
        "update audit_event set reason = 'x' where seq = 2100 and tenant_id = '%s'"
            .formatted(tenant));
    assertThat(wholeVerdict(tenant, hasty).firstBadSeq()).isEqualTo(2_100);
  }

  @Test
  void brokenChainIsCountedAndLogged() {
    Counter broken = Metrics.counter("faultline.audit.broken");
    double before = broken.count();
    AuditEntries entries = mock();
    when(entries.verify(0)).thenReturn(new Verdict(true, 3, null, 0, null));
    AuditController controller = new AuditController(entries);
    controller.verify(null);
    assertThat(broken.count()).isEqualTo(before);

    when(entries.verify(0)).thenReturn(new Verdict(false, 2, null, 4, null));
    controller.verify(null);
    assertThat(broken.count()).as("entries that wait for their seal").isEqualTo(before);

    when(entries.verify(0)).thenReturn(new Verdict(false, 2, 3L, 0, null));
    controller.verify(null);
    assertThat(broken.count()).isEqualTo(before + 1);
  }

  @Test
  void numberBeyondTheEndIsNoBrokenChain() {
    refused(
        verifyOverHttp(PEOPLE.staff(VELDMARK, "auditor"), "{\"after\": 9223372036854775807}"),
        422,
        "validation");
    refused(
        verifyOverHttp(PEOPLE.staff(VELDMARK, "auditor"), "{\"after\": -1}"), 400, "validation");
    refused(
        verifyOverHttp(PEOPLE.staff(VELDMARK, "auditor"), "{\"after\": 0.5}"), 400, "validation");
    assertThat(
            verifyOverHttp(PEOPLE.staff(VELDMARK, "auditor"), "{\"after\": 0.0}")
                .getStatus()
                .value())
        .isEqualTo(200);
  }

  @Test
  void onlyAFewVerifyAtTheSameTimeSoTheOthersKeepTheirConnections() throws Exception {
    AuditEntries entries = mock();
    CountDownLatch inside = new CountDownLatch(2);
    CountDownLatch mayLeave = new CountDownLatch(1);
    when(entries.verify(0))
        .thenAnswer(
            call -> {
              inside.countDown();
              assertThat(mayLeave.await(10, TimeUnit.SECONDS)).isTrue();
              return new Verdict(true, 0, null, 0, null);
            });
    AuditController controller = new AuditController(entries);
    try (ExecutorService threads = Executors.newFixedThreadPool(2)) {
      List<Future<Verdict>> running =
          List.of(
              threads.submit(() -> controller.verify(null)),
              threads.submit(() -> controller.verify(null)));
      assertThat(inside.await(10, TimeUnit.SECONDS)).isTrue();
      assertThatThrownBy(() -> controller.verify(null))
          .isInstanceOfSatisfying(
              ErrorResponseException.class,
              refusal -> assertThat(refusal.getStatusCode().value()).isEqualTo(429));
      mayLeave.countDown();
      for (Future<Verdict> one : running) {
        assertThat(one.get().ok()).isTrue();
      }
    }
    assertThat(controller.verify(null).ok()).isTrue();
  }

  @Test
  @ExtendWith(OutputCaptureExtension.class)
  void f04_lastNumberAndHashOfEveryOperatorAreLogged(CapturedOutput output) {
    UUID one = filled(3);
    UUID two = filled(2);

    anotherSealer(sealLogin()).logHeads();

    for (UUID tenant : List.of(one, two)) {
      int last = tenant.equals(one) ? 3 : 2;
      assertThat(output.getAll())
          .contains("audit head of %s: %d %s".formatted(tenant, last, lastHash(tenant)));
    }
  }

  @Test
  void entryThatWaitsTooLongForItsSealIsAnError() throws SQLException {
    UUID tenant = UUID.randomUUID();
    try (Connection blocker = DriverManager.getConnection(url, "fault_seal", sealPassword);
        Statement work = blocker.createStatement()) {
      blocker.setAutoCommit(false);
      work.execute("insert into audit_seal values ('%s', 0, 'x')".formatted(tenant));
      note(tenant, "waits");
      AuditEntries later =
          new AuditEntries(database, transaction, Clock.offset(clock, Duration.ofMinutes(2)));
      assertThat(verify(tenant).unsealedTooLong()).isZero();
      assertThat(TenantContext.<Verdict, RuntimeException>call(tenant, () -> later.verify(0)))
          .isEqualTo(new Verdict(false, 0, null, 1, null));
      AuditEntries earlier =
          new AuditEntries(database, transaction, Clock.offset(clock, Duration.ofMinutes(-2)));
      assertThat(
              TenantContext.<Verdict, RuntimeException>call(tenant, () -> earlier.verify(0)).ok())
          .as("an entry of the future")
          .isFalse();
      Sealer sealer = anotherSealer(sealLogin());
      assertThat(sealer.oldestWithoutASeal(Clock.offset(clock, Duration.ofMinutes(2))))
          .isBetween(Duration.ofMinutes(2), Duration.ofMinutes(3));
      assertThat(sealer.oldestWithoutASeal(Clock.offset(clock, Duration.ofDays(-1)))).isZero();
      blocker.rollback();
    }
    awaitSealed(tenant, 1);
  }

  @Test
  void entryLivesAndDiesWithItsChange() {
    UUID tenant = UUID.randomUUID();
    assertThatThrownBy(
            () -> TenantContext.run(tenant, () -> audit.record("a", "b", "c", null, null, null)))
        .isInstanceOf(IllegalStateException.class);
    assertThatThrownBy(
            () ->
                transaction.executeWithoutResult(
                    begun -> audit.record("a", "b", "c", null, null, null)))
        .isInstanceOf(IllegalStateException.class);

    String text = fresh();
    assertThatThrownBy(
            () ->
                in(
                    tenant,
                    () -> {
                      database
                          .sql("insert into probe_note (id, tenant_id, text) values (?, ?, ?)")
                          .params(UUID.randomUUID(), tenant, text)
                          .update();
                      audit.record(null, "probe", text, null, null, null);
                      return null;
                    }))
        .isInstanceOf(DataIntegrityViolationException.class);
    assertThat(
            in(
                tenant,
                () ->
                    database
                        .sql("select count(*) from probe_note where text = ?")
                        .param(text)
                        .query(Long.class)
                        .single()))
        .isZero();
  }

  @Test
  void f04T04_secretNeverReachesTheTable() {
    UUID tenant = UUID.randomUUID();
    in(
        tenant,
        () -> {
          audit.record(
              "probe.noted",
              "probe",
              "secret",
              Map.of("community", "open-sesame-1", "token", "open-sesame-2"),
              new Marked("core-1", "open-sesame-3"),
              null);
          return null;
        });
    assertThat(count(tenant, "e::text like '%open-sesame%'")).isZero();
    assertThat(count(tenant, "before->>'token' = '***' and after->>'phrase' = '***'")).isOne();
  }

  @Test
  void f04T06_onlyPermittedPeopleReadAndOnlyTheirTenant() {
    String object = fresh();
    note(VELDMARK, object);
    audit.recordAlone(Tenant.PLATFORM, "probe.noted", "probe", object, null);

    assertThat(items(get("?objectId=" + object, PEOPLE.staff(VELDMARK, "auditor")))).hasSize(1);
    assertThat(items(get("?objectId=" + object, PEOPLE.staff(VELDMARK, "tenant_admin"))))
        .hasSize(1);
    assertThat(items(get("?objectId=" + object, PEOPLE.staff(OSTREL, "auditor")))).isEmpty();
    assertThat(items(get("?objectId=" + object, PEOPLE.withoutTenant("platform_admin"))))
        .singleElement()
        .satisfies(entry -> assertThat(entry.get("action").asString()).isEqualTo("probe.noted"));
    for (String path : List.of("", "/export")) {
      refused(get(path, PEOPLE.staff(VELDMARK, "network_engineer")), 403, "permission-denied");
      refused(get(path, PEOPLE.withoutTenant("auditor")), 403, "permission-denied");
    }
    refused(
        verifyOverHttp(PEOPLE.staff(VELDMARK, "network_engineer"), null), 403, "permission-denied");
  }

  @Test
  void refusedAttemptIsAnEntryOfItsOwn() {
    String name = "person-" + fresh();
    String engineer =
        PEOPLE.token(
            Map.of(
                "tenant_id",
                VELDMARK.toString(),
                "roles",
                List.of("network_engineer"),
                "sub",
                "subject-7",
                "preferred_username",
                name));
    call(
        HttpMethod.GET,
        PATH,
        engineer,
        null,
        headers -> {
          headers.set("X-Faultline-Client", "2001:db8::7");
          headers.set("traceparent", "00-0af7651916cd43dd8448eb211c80319c-b7ad6b7169203331-01");
        });

    get("", engineer);
    List<JsonNode> entries = items(get("?actor=" + name, PEOPLE.staff(VELDMARK, "auditor")));
    assertThat(entries).as("once a minute").hasSize(1);
    JsonNode entry = entries.getFirst();
    assertThat(entry.get("action").asString()).isEqualTo("access.denied");
    assertThat(entry.get("objectId").asString()).isEqualTo("audit:read");
    assertThat(entry.get("after").get("endpoint").asString()).isEqualTo("GET " + PATH);
    assertThat(entry.get("actorId").asString()).isEqualTo("subject-7");
    assertThat(entry.get("actorAddress").asString()).isEqualTo("2001:db8::7");
    assertThat(entry.get("traceId").asString()).isEqualTo("0af7651916cd43dd8448eb211c80319c");
  }

  @Test
  void pagesFollowEachOtherWithoutGapOrRepeat() {
    String action = "paged." + fresh();
    IntStream.range(0, 7)
        .forEach(
            number -> audit.recordAlone(VELDMARK, action, "probe", String.valueOf(number), null));
    String auditor = PEOPLE.staff(VELDMARK, "auditor");
    List<String> seen = new ArrayList<>();
    String cursor = "";
    do {
      EntityExchangeResult<String> page = get("?limit=3&action=" + action + cursor, auditor);
      items(page).forEach(entry -> seen.add(entry.get("objectId").asString()));
      JsonNode next = json(page).get("nextCursor");
      cursor = next.isNull() ? null : "&cursor=" + next.asString();
    } while (cursor != null);
    assertThat(seen).containsExactly("6", "5", "4", "3", "2", "1", "0");
  }

  @ParameterizedTest
  @CsvSource({
    "?limit=0, 400",
    "?limit=201, 400",
    "?from=yesterday, 422",
    "?to=, 422",
    "?to=2027-01-02T00:00:00%2B23:00, 422",
    "?from=2027-01-02T00:00:00Z&to=2027-01-01T00:00:00Z, 422",
    "?cursor=rubbish, 422",
    "?cursor=cnViYmlzaCBydWJiaXNo, 422",
    "?actor=%00, 422"
  })
  void unusableWishIsRefused(String query, int status) {
    refused(get(query, PEOPLE.staff(VELDMARK, "auditor")), status, "validation");
  }

  @Test
  void periodBeyondTheCalendarOfTheDatabaseIsCutToIt() {
    assertThat(
            get(
                    "?from=-200000-01-01T00:00:00Z&to=%2B200000-01-01T00:00:00Z&limit=1",
                    PEOPLE.staff(VELDMARK, "auditor"))
                .getStatus()
                .value())
        .isEqualTo(200);
  }

  @Test
  void exportKeepsQuotesAndLinesAndDefusesFormulas() {
    String action = "export." + fresh();
    audit.recordAlone(VELDMARK, action, "probe", "a \"b\",\r\nc", null);
    audit.recordAlone(VELDMARK, action, "probe", "=HYPERLINK(1)", null);
    EntityExchangeResult<String> answer =
        get("/export?action=" + action, PEOPLE.staff(VELDMARK, "auditor"));

    assertThat(answer.getResponseHeaders().getFirst(HttpHeaders.CONTENT_DISPOSITION))
        .isEqualTo("attachment; filename=\"audit.csv\"");
    assertThat(answer.getResponseBody())
        .startsWith("\uFEFFtime,person,address,action,object type,object,")
        .contains(",\"a \"\"b\"\",\r\nc\",")
        .contains(",\"'=HYPERLINK(1)\",");
  }

  @Test
  void fiftyEntriesCostAsManyRoundTripsAsOne() {
    AuditEntries entries = new AuditEntries(database, transaction, clock);
    assertThat(sealTrips(50)).hasSameSizeAs(sealTrips(1));
    UUID tenant = filled(50);
    List<List<String>> reads =
        Stream.of(1, 50)
            .map(
                most ->
                    trips.during(
                        () ->
                            TenantContext.run(
                                tenant,
                                () -> assertThat(entries.newest(ALL, null, most)).hasSize(most))))
            .toList();
    assertThat(reads.getFirst()).hasSize(1).hasSameSizeAs(reads.getLast());
  }

  private List<String> sealTrips(int entries) {
    Sealer sealer = anotherSealer(trips.watching(sealLogin()));
    List<String> seen;
    do {
      UUID tenant = UUID.randomUUID();
      in(
          tenant,
          () -> {
            IntStream.range(0, entries)
                .forEach(number -> audit.record("a", "b", "c", null, null, null));
            return null;
          });
      seen = trips.during(() -> sealer.sealAll(tenant));
    } while (seen.stream().noneMatch(statement -> statement.contains("update audit_event")));
    return seen;
  }

  private DataSource sealLogin() {
    return new DriverManagerDataSource(url, "fault_seal", sealPassword);
  }

  private static Sealer anotherSealer(DataSource login) {
    return new Sealer(
        JdbcClient.create(login), new TransactionTemplate(new JdbcTransactionManager(login)));
  }

  private UUID filled(int entries) {
    UUID tenant = UUID.randomUUID();
    in(
        tenant,
        () -> {
          IntStream.rangeClosed(1, entries)
              .forEach(
                  number ->
                      audit.record(
                          "probe.noted",
                          "probe",
                          "n-" + number,
                          Map.of("number", number - 1),
                          Map.of("number", number),
                          null));
          return null;
        });
    awaitSealed(tenant, entries);
    return tenant;
  }

  private void note(UUID tenant, String object) {
    audit.recordAlone(tenant, "probe.noted", "probe", object, Map.of("text", object));
  }

  private void awaitSealed(UUID tenant, int entries) {
    await().atMost(PATIENCE).until(() -> count(tenant, "seq is not null") == entries);
  }

  private long sealed(UUID tenant, String object) {
    return count(tenant, "seq is not null and object_id = '" + object + "'");
  }

  private long count(UUID tenant, String condition) {
    return in(
        tenant,
        () ->
            database
                .sql("select count(*) from audit_event e where " + condition)
                .query(Long.class)
                .single());
  }

  private String lastHash(UUID tenant) {
    return in(
        tenant,
        () ->
            database
                .sql("select hash from audit_event order by seq desc limit 1")
                .query(String.class)
                .single());
  }

  private List<Long> numbers(UUID tenant) {
    return in(
        tenant,
        () ->
            database
                .sql("select seq from audit_event order by id")
                .query(Long.class)
                .list()
                .stream()
                .sorted()
                .toList());
  }

  private Verdict verify(UUID tenant) {
    return TenantContext.call(
        tenant, () -> new AuditEntries(database, transaction, clock).verify(0));
  }

  private Verdict wholeVerdict(UUID tenant, Clock pace) {
    AuditEntries entries = new AuditEntries(database, transaction, pace);
    long after = 0;
    Verdict verdict;
    do {
      long from = after;
      verdict = TenantContext.call(tenant, () -> entries.verify(from));
      after += verdict.checked();
    } while (verdict.next() != null);
    return new Verdict(verdict.ok(), after, verdict.firstBadSeq(), verdict.unsealedTooLong(), null);
  }

  private <T> T in(UUID tenant, Supplier<T> work) {
    return TenantContext.call(tenant, () -> transaction.execute(begun -> work.get()));
  }

  private static void together(List<? extends Runnable> work) throws Exception {
    try (ExecutorService threads = Executors.newFixedThreadPool(work.size())) {
      List<Future<?>> running = new ArrayList<>();
      work.forEach(part -> running.add(threads.submit(part)));
      for (Future<?> part : running) {
        part.get();
      }
    }
  }

  private static void asSuperuser(String statement) {
    try {
      ExecResult result =
          LocalService.POSTGRES
              .container()
              .execInContainer(
                  "psql",
                  "-U",
                  "postgres",
                  "-d",
                  "fl_fault",
                  "-v",
                  "ON_ERROR_STOP=1",
                  "-c",
                  statement);
      assertThat(result.getExitCode()).as(result.getStderr()).isZero();
    } catch (IOException | InterruptedException failed) {
      throw new IllegalStateException(failed);
    }
  }

  private EntityExchangeResult<String> get(String query, String token) {
    return call(HttpMethod.GET, PATH + query, token, null, headers -> {});
  }

  private EntityExchangeResult<String> verifyOverHttp(String token, @Nullable String body) {
    return call(HttpMethod.POST, PATH + "/verify", token, body, headers -> {});
  }

  private EntityExchangeResult<String> call(
      HttpMethod method,
      String path,
      String token,
      @Nullable String body,
      Consumer<HttpHeaders> headers) {
    var request =
        client
            .method(method)
            .uri(java.net.URI.create(path))
            .headers(
                all -> {
                  all.setBearerAuth(token);
                  all.setContentType(MediaType.APPLICATION_JSON);
                  headers.accept(all);
                });
    return (body == null ? request : request.body(body))
        .exchange()
        .expectBody(String.class)
        .returnResult();
  }

  private static void refused(EntityExchangeResult<String> answer, int status, String code) {
    assertThat(answer.getStatus().value()).as(answer.getResponseBody()).isEqualTo(status);
    assertThat(json(answer).get("code").asString()).isEqualTo(code);
  }

  private static List<JsonNode> items(EntityExchangeResult<String> answer) {
    assertThat(answer.getStatus().value()).as(answer.getResponseBody()).isEqualTo(200);
    return Stream.of(json(answer).get("items")).flatMap(all -> all.valueStream()).toList();
  }

  private static JsonNode json(EntityExchangeResult<String> answer) {
    return JsonMapper.shared().readTree(answer.getResponseBody());
  }

  private static List<Long> upTo(int last) {
    return LongStream.rangeClosed(1, last).boxed().toList();
  }

  private static String fresh() {
    return UUID.randomUUID().toString();
  }
}
