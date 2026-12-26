package dev.faultline.inventory;

import static dev.faultline.inventory.Calls.RESOURCES;
import static dev.faultline.platformtest.TestIdentity.OSTREL;
import static dev.faultline.platformtest.TestIdentity.VELDMARK;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import dev.faultline.inventory.Calls.Answer;
import dev.faultline.inventory.application.ImportStore.Import;
import dev.faultline.inventory.application.ImportStore.Mode;
import dev.faultline.inventory.application.ImportStore.State;
import dev.faultline.inventory.application.Imports;
import dev.faultline.inventory.domain.ImportFile;
import dev.faultline.platform.audit.Caller;
import dev.faultline.platform.tenancy.TenantContext;
import dev.faultline.platformtest.RoundTrips;
import dev.faultline.platformtest.TestIdentity;
import java.io.IOException;
import java.net.InetAddress;
import java.net.Socket;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureRestTestClient;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.web.servlet.client.RestTestClient;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;

@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@AutoConfigureRestTestClient
@ContextConfiguration(initializers = InventoryServices.class)
@org.springframework.context.annotation.Import(RoundTrips.class)
class ImportsIT {

  private static final String IMPORTS = "/api/inventory/v1/imports";
  private static final String HEAD = String.join(",", ImportFile.COLUMNS) + "\n";
  private static final Duration PATIENCE = Duration.ofSeconds(60);

  private final String mark = UUID.randomUUID().toString().substring(0, 13);
  private final String site = "Region=R" + mark + "/Site=S";
  private final String base =
      """
      Region=R%1$s,REGION,R%1$s,,,,,installed,,,,
      %2$s,SITE,S,,,,,installed,Region=R%1$s,,,
      %2$s/PowerUnit=P,POWER_UNIT,P,,,,,installed,%2$s,,,
      """
          .formatted(mark, site);

  @LocalServerPort private int port;
  private final Calls engineer;
  private final Calls stranger;

  @Autowired private Imports imports;
  @Autowired private RoundTrips trips;
  @Autowired private JdbcClient database;
  @Autowired private TransactionTemplate transaction;
  @Autowired private Environment environment;

  @Autowired
  ImportsIT(RestTestClient client) {
    engineer = new Calls(client, TestIdentity.shared().staff(VELDMARK, "network_engineer"));
    stranger = new Calls(client, TestIdentity.shared().staff(OSTREL, "network_engineer"));
  }

  @Test
  void f05T05_dryRunNamesTheWrongRowsAndApplyWritesUpToTheFirstBatchWithOne() throws Exception {
    String file = HEAD + base + routers(3, 1_000, 698, 798, 998);

    JsonNode tried = finished(send(file, "DRY_RUN"));

    assertThat(tried.get("state").asString()).isEqualTo("DONE");
    assertThat(sums(tried)).containsExactly(1_000, 997, 0, 0, 3);
    assertThat(wrong(tried))
        .containsExactly(
            "700 validation serial", "800 validation serial", "1000 validation serial");
    assertThat(inside()).isEmpty();

    JsonNode applied = finished(send(file, "APPLY"));

    assertThat(applied.get("state").asString()).isEqualTo("STOPPED");
    assertThat(sums(applied)).containsExactly(500, 500, 0, 0, 3);
    assertThat(applied.get("rowsDone").asInt()).isEqualTo(500);
    assertThat(inside()).hasSize(500);
    JsonNode later = lines(applied, "?limit=1&cursor=" + cursorAfter(501)).get("items").get(0);
    assertThat(later.get("row").asInt()).isEqualTo(502);
    assertThat(later.get("outcome").isNull()).isTrue();

    JsonNode repaired = finished(send(HEAD + base + routers(3, 1_000), "APPLY"));

    assertThat(repaired.get("state").asString()).isEqualTo("DONE");
    assertThat(sums(repaired)).containsExactly(1_000, 500, 0, 500, 0);
    assertThat(inside()).hasSize(1_000);
  }

  @Test
  void importIsWrittenInTheNameOfThePersonWithHistoryRelationsAndOneAuditEntry() throws Exception {
    JsonNode done = finished(send(HEAD + base + routers(3, 5), "APPLY"));

    JsonNode router =
        engineer.get(RESOURCES + "?role=OLT&site=" + idOfTheSite()).body().get("items").get(0);
    String path = RESOURCES + "/" + router.get("id").asString();
    JsonNode past = engineer.get(path + "/history").body().get("items").get(0);
    assertThat(past.get("actorName").asString()).isEqualTo("test.person");
    JsonNode relation = engineer.get(path + "/relations").body().get("items").get(0);
    assertThat(relation.get("relation").get("type").asString()).isEqualTo("POWERED_BY");
    assertThat(relation.get("other").get("dn").asString()).isEqualTo(site + "/PowerUnit=P");
    await()
        .atMost(PATIENCE)
        .until(
            () ->
                TopicRecords.of(
                            "inventory.relation-changed.v1",
                            VELDMARK,
                            relation.get("relation").get("id").asString())
                        .size()
                    == 1);
    Calls admin =
        new Calls(engineer.client(), TestIdentity.shared().staff(VELDMARK, "tenant_admin"));
    JsonNode entries =
        admin
            .get("/api/inventory/v1/audit-events?objectId=" + done.get("id").asString())
            .body()
            .get("items");
    assertThat(entries).hasSize(1);
    assertThat(entries.get(0).get("action").asString()).isEqualTo("inventory.imported");
    assertThat(entries.get(0).get("actorName").asString()).isEqualTo("test.person");
    assertThat(entries.get(0).get("after").get("created").asInt()).isEqualTo(5);
  }

  @Test
  void otherPowerUnitAndEmptyCellsAreTakenOver() throws Exception {
    finished(send(HEAD + base + routers(3, 4), "APPLY"));
    String second = site + "/PowerUnit=Q";
    String changed =
        "%s,POWER_UNIT,Q,,,,,installed,%s,,,\n".formatted(second, site)
            + routers(3, 4).replace("PowerUnit=P", "PowerUnit=Q").replace("Acme", "");

    JsonNode done = finished(send(HEAD + changed, "APPLY"));

    assertThat(sums(done)).containsExactly(2, 1, 1, 0, 0);
    JsonNode router =
        engineer.get(RESOURCES + "?role=OLT&site=" + idOfTheSite()).body().get("items").get(0);
    assertThat(router.get("vendor").isNull()).isTrue();
    assertThat(router.get("version").asInt()).isEqualTo(2);
    String path = RESOURCES + "/" + router.get("id").asString() + "/relations";
    assertThat(powerOf(path)).containsExactly(second);

    finished(send(HEAD + routers(3, 4), "APPLY"));

    assertThat(powerOf(path)).containsExactly(site + "/PowerUnit=P");
  }

  private List<String> powerOf(String relations) {
    return engineer
        .get(relations)
        .body()
        .get("items")
        .valueStream()
        .map(one -> one.get("other").get("dn").asString())
        .toList();
  }

  @Test
  void needsComeWithTheFileAsOneGroupAndMayChange() throws Exception {
    String head = HEAD.strip() + ",depends_on\n";
    String places = base.replace("\n", ",\n");
    String router = "%1$s/ManagedElement=%2$s,MANAGED_ELEMENT,%2$s,OLT,,,,,%1$s,,,,%3$s\n";
    String first = router.formatted(site, "A", "");
    String second = router.formatted(site, "B", "");
    String third = router.formatted(site, "C", site + "/ManagedElement=A");
    finished(send(head + places + first + second + third, "APPLY"));

    JsonNode group = groupOf("C");

    assertThat(group.get("name").asString()).isEqualTo("uplink");
    assertThat(group.get("providers").findValuesAsString("name")).containsExactly("A");
    String both = site + "/ManagedElement=A;" + site + "/ManagedElement=B";
    JsonNode again = finished(send(head + router.formatted(site, "C", both), "APPLY"));
    assertThat(sums(again)).containsExactly(1, 0, 1, 0, 0);
    assertThat(groupOf("C").get("id")).isEqualTo(group.get("id"));
    assertThat(groupOf("C").get("providers")).hasSize(2);
    assertThat(groupOf("C").get("minUp").asInt()).isOne();
  }

  private JsonNode groupOf(String name) throws Exception {
    String query = "?role=OLT&name=" + name + "&site=" + idOfTheSite();
    String id = engineer.get(RESOURCES + query).body().get("items").get(0).get("id").asString();
    return engineer.get(RESOURCES + "/" + id + "/dependencies").body().get("groups").get(0);
  }

  @Test
  void addressThatIsNoneIsAFaultOfItsRowAndSerialsMayMoveOn() throws Exception {
    String one = routers(3, 4);
    String wrong = one.replace(site + ",,,", site + ",router.example,,");
    finished(send(HEAD + base + one, "APPLY"));

    assertThat(wrong(finished(send(HEAD + wrong, "DRY_RUN"))))
        .containsExactly("2 validation mgmt_address");
    String serial = serial(3);
    String moved =
        one.replace(serial, "SER-" + mark + "-X")
            + routers(10, 510)
            + routers(4, 5).replace(serial(4), serial);
    assertThat(sums(finished(send(HEAD + moved, "DRY_RUN")))).containsExactly(502, 501, 1, 0, 0);
    assertThat(sums(finished(send(HEAD + moved, "APPLY")))).containsExactly(502, 501, 1, 0, 0);
  }

  @Test
  void largeFileIsTakenUpToTenMebibytes() throws Exception {
    String wide = "x".repeat(1_048_576);
    HttpResponse<String> taken = send(HEAD + base + "a,REGION," + wide + ",,,,,,,,,\n", "DRY_RUN");
    HttpResponse<String> refused = send(HEAD + wide.repeat(10), "DRY_RUN");

    assertThat(wrong(finished(taken))).containsExactly("5 wrong-row name");
    assertThat(refused.statusCode()).isEqualTo(413);
    assertThat(refused.body()).contains("10 MiB");
  }

  @Test
  void secondLargeFileWaitsAndIsThenAskedToComeAgain() throws Exception {
    byte[] body = (HEAD + base).getBytes(UTF_8);
    String head =
        """
        POST %s?mode=DRY_RUN&fileName=slow.csv HTTP/1.1
        Host: localhost
        Connection: close
        Authorization: Bearer %s
        Content-Type: text/csv
        Idempotency-Key: %s
        Content-Length: %d

        """
            .formatted(IMPORTS, engineer.token(), UUID.randomUUID(), body.length)
            .replace("\n", "\r\n");
    try (Socket slow = new Socket(InetAddress.getLoopbackAddress(), port)) {
      slow.getOutputStream().write(head.getBytes(UTF_8));
      await().atMost(PATIENCE).untilAsserted(this::anotherOneIsAskedToComeAgain);
      slow.getOutputStream().write(body);
      assertThat(new String(slow.getInputStream().readAllBytes(), UTF_8))
          .startsWith("HTTP/1.1 202");
    }
    assertThat(send(HEAD + base, "DRY_RUN").statusCode()).isEqualTo(202);
  }

  @Test
  void fileThatCannotBeReadIsRefusedAtOnce() throws Exception {
    HttpResponse<String> noColumns = send("a,b\n1,2\n", "DRY_RUN");
    HttpResponse<String> noMode = send(HEAD + base, "NOW");

    assertThat(noColumns.statusCode()).isEqualTo(422);
    assertThat(Calls.JSON.readTree(noColumns.body()).get("code").asString())
        .isEqualTo("unreadable-file");
    assertThat(noMode.statusCode()).isEqualTo(400);
  }

  @Test
  void strangerAndOperatorSeeNoImport() throws Exception {
    JsonNode mine = finished(send(HEAD + base, "DRY_RUN"));
    String path = IMPORTS + "/" + mine.get("id").asString();
    Calls operator =
        new Calls(engineer.client(), TestIdentity.shared().staff(VELDMARK, "noc_operator"));

    Answer other = stranger.get(path);
    assertThat(other.status()).isEqualTo(404);
    assertThat(other.code()).isEqualTo("import-not-found");
    assertThat(stranger.get(path + "/rows").status()).isEqualTo(404);
    assertThat(operator.get(path).status()).isEqualTo(403);
  }

  @Test
  void importThatDoesNotMoveIsCalledStuckAndOldOnesAreForgotten() {
    UUID tenant = OSTREL;
    Import waiting = begin(tenant, HEAD + base, Mode.DRY_RUN);
    await().atMost(PATIENCE).until(() -> state(tenant, waiting.id()) == State.DONE);
    age(tenant, waiting.id(), "16 minutes");
    assertThat(stranger.get(IMPORTS + "/" + waiting.id()).body().get("state").asString())
        .isEqualTo("STUCK");
    assertThat(TenantContext.<Integer, RuntimeException>call(tenant, () -> imports.forget(20)))
        .isZero();

    age(tenant, waiting.id(), "31 days");

    assertThat(TenantContext.<Integer, RuntimeException>call(tenant, () -> imports.forget(20)))
        .isEqualTo(1);
    assertThat(stranger.get(IMPORTS + "/" + waiting.id()).status()).isEqualTo(404);
  }

  @Test
  void f05_oneAndFiftyRowsNeedTheSameRoundTrips() {
    UUID tenant = UUID.randomUUID();
    goOn(tenant, begin(tenant, HEAD + base, Mode.APPLY));
    Import one = begin(tenant, HEAD + routers(0, 1), Mode.APPLY);
    Import fifty = begin(tenant, HEAD + routers(1, 51), Mode.APPLY);
    Import many = begin(tenant, HEAD + routers(51, 552), Mode.APPLY);
    Import dry = begin(tenant, HEAD + routers(51, 552), Mode.DRY_RUN);

    List<String> few = trips.during(() -> goOn(tenant, one));
    List<String> more = trips.during(() -> goOn(tenant, fifty));

    assertThat(more).isEqualTo(few).hasSize(10);
    assertThat(trips.during(() -> goOn(tenant, many))).hasSize(8);
    assertThat(trips.during(() -> goOn(tenant, dry))).hasSize(6);
    assertThat(state(tenant, fifty.id())).isEqualTo(State.DONE);
    assertThat(state(tenant, many.id())).isEqualTo(State.RUNNING);
  }

  @Test
  void f05_oneStatementNeverCarriesAWholeLargeFile() throws SQLException {
    UUID tenant = UUID.randomUUID();
    asOwner(
        """
        create function refuse_many_rows() returns trigger language plpgsql as $$
        begin
          if (select count(*) from fresh) > 5000 then
            raise exception '% rows in one statement', (select count(*) from fresh);
          end if;
          return null;
        end
        $$;
        create trigger many_rows after insert on import_row referencing new table as fresh
          for each statement execute function refuse_many_rows();
        """);
    try {
      Import file = begin(tenant, HEAD + routers(0, 20_000), Mode.DRY_RUN);
      assertThat(state(tenant, file.id())).isEqualTo(State.WAITING);
    } finally {
      asOwner("drop trigger many_rows on import_row; drop function refuse_many_rows()");
    }
  }

  @Test
  void f05_oneAndFiftyRowsAreKeptInTheSameRoundTrips() {
    UUID tenant = UUID.randomUUID();

    List<String> one = trips.during(() -> begin(tenant, HEAD + routers(0, 1), Mode.DRY_RUN));
    List<String> fifty = trips.during(() -> begin(tenant, HEAD + routers(0, 50), Mode.DRY_RUN));

    assertThat(fifty).isEqualTo(one);
  }

  @Test
  void batchGoesThroughTheFileOnceAtMostWhilePostgresKnowsNothingAboutTheTable() throws Exception {
    UUID tenant = UUID.randomUUID();
    Import file = begin(tenant, HEAD + base + routers(3, 10_000), Mode.DRY_RUN);
    long onceAndTheBatchItself = 10_000 + 2 * 500;
    forgetWhatPostgresKnows();

    Long read =
        TenantContext.call(
            tenant,
            () ->
                transaction.execute(
                    begun -> {
                      imports.goOn(file.id());
                      return database
                          .sql(
                              """
                              select seq_tup_read + idx_tup_fetch from pg_stat_xact_user_tables
                               where relname = 'import_row'
                              """)
                          .query(Long.class)
                          .single();
                    }));

    assertThat(read).isBetween(500L, onceAndTheBatchItself);
  }

  private void forgetWhatPostgresKnows() throws SQLException {
    asOwner(
        """
        select pg_clear_attribute_stats('public', 'import_row', attname, false)
          from pg_attribute
         where attrelid = 'import_row'::regclass and attnum > 0 and not attisdropped
        """);
  }

  private void asOwner(String sql) throws SQLException {
    try (Connection owner =
            DriverManager.getConnection(
                environment.getRequiredProperty("spring.datasource.url"),
                environment.getRequiredProperty("spring.flyway.user"),
                environment.getRequiredProperty("spring.flyway.password"));
        Statement statement = owner.createStatement()) {
      statement.execute(sql);
    }
  }

  private Import begin(UUID tenant, String content, Mode mode) {
    return TenantContext.call(
        tenant,
        () ->
            Caller.onBehalfOf(
                "somebody",
                "test.person",
                () ->
                    imports.begin(
                        "network.csv",
                        "0".repeat(64),
                        mode,
                        ImportFile.of(content.getBytes(UTF_8)))));
  }

  private Optional<Import> goOn(UUID tenant, Import file) {
    return TenantContext.call(tenant, () -> imports.goOn(file.id()));
  }

  private State state(UUID tenant, UUID id) {
    return TenantContext.call(tenant, () -> imports.get(id)).state();
  }

  private void age(UUID tenant, UUID id, String time) {
    TenantContext.run(
        tenant,
        () ->
            transaction.executeWithoutResult(
                begun ->
                    database
                        .sql(
                            """
                            update import_batch
                               set state = 'WAITING', created_at = now() - ?::interval,
                                   moved_at = now() - ?::interval
                             where id = ?
                            """)
                        .params(time, time, id)
                        .update()));
  }

  private String routers(int first, int end, int... wrong) {
    List<Integer> broken = IntStream.of(wrong).boxed().toList();
    return IntStream.range(first, end)
        .mapToObj(
            number ->
                "%1$s/ManagedElement=E%2$d,MANAGED_ELEMENT,E%2$d,OLT,Acme,X1,%3$s,installed,%1$s,,,%1$s/PowerUnit=P\n"
                    .formatted(
                        site, number, broken.contains(number) ? "!" + number : serial(number)))
        .collect(Collectors.joining());
  }

  private String serial(int number) {
    return "SER-" + mark + "-" + number;
  }

  private HttpResponse<String> send(String content, String mode)
      throws IOException, InterruptedException {
    try (HttpClient client = HttpClient.newHttpClient()) {
      return client.send(
          request(mode, HttpRequest.BodyPublishers.ofString(content)),
          HttpResponse.BodyHandlers.ofString());
    }
  }

  private HttpRequest request(String mode, HttpRequest.BodyPublisher body) {
    return HttpRequest.newBuilder(
            URI.create(
                "http://127.0.0.1:%d%s?mode=%s&fileName=%s"
                    .formatted(port, IMPORTS, mode, URLEncoder.encode("net work.csv", UTF_8))))
        .header("Authorization", "Bearer " + engineer.token())
        .header("Content-Type", "text/csv")
        .header("Idempotency-Key", UUID.randomUUID().toString())
        .POST(body)
        .build();
  }

  private JsonNode finished(HttpResponse<String> taken) {
    assertThat(taken.statusCode()).as(taken.body()).isEqualTo(202);
    String path = taken.headers().firstValue("Location").orElseThrow();
    await()
        .atMost(PATIENCE)
        .until(
            () ->
                List.of("DONE", "STOPPED")
                    .contains(engineer.get(path).body().get("state").asString()));
    return engineer.get(path).body();
  }

  private void anotherOneIsAskedToComeAgain() throws IOException, InterruptedException {
    HttpResponse<String> second = send(HEAD + base, "DRY_RUN");
    assertThat(second.statusCode()).isEqualTo(503);
    assertThat(second.body()).contains("busy");
  }

  private static List<Integer> sums(JsonNode file) {
    return List.of("rowsDone", "created", "updated", "same", "failed").stream()
        .map(name -> file.get(name).asInt())
        .toList();
  }

  private JsonNode lines(JsonNode file, String query) {
    return engineer.get(IMPORTS + "/" + file.get("id").asString() + "/rows" + query).body();
  }

  private List<String> wrong(JsonNode file) {
    return lines(file, "?outcome=ERROR")
        .get("items")
        .valueStream()
        .map(
            line ->
                String.join(
                    " ",
                    line.get("row").asString(),
                    line.get("fault").get("code").asString(),
                    line.get("fault").get("column").asString()))
        .toList();
  }

  private static String cursorAfter(int row) {
    return Base64.getUrlEncoder()
        .withoutPadding()
        .encodeToString(Integer.toString(row).getBytes(UTF_8));
  }

  private String idOfTheSite() {
    return engineer
        .get(RESOURCES + "?kind=REGION&name=R" + mark)
        .body()
        .get("items")
        .valueStream()
        .map(region -> engineer.get(RESOURCES + "/" + region.get("id").asString() + "/children"))
        .map(children -> children.body().get("items").get(0).get("id").asString())
        .findFirst()
        .orElseThrow();
  }

  private List<Map<String, Object>> inside() {
    return TenantContext.call(
        VELDMARK,
        () ->
            transaction.execute(
                begun ->
                    database
                        .sql("select id from resource where dn = ? or dn like ? limit 2000")
                        .params("Region=R" + mark, "Region=R" + mark + "/%")
                        .query()
                        .listOfRows()));
  }
}
