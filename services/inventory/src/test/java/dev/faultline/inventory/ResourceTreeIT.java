package dev.faultline.inventory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import dev.faultline.inventory.application.RelationStore;
import dev.faultline.inventory.application.Relations;
import dev.faultline.inventory.application.ResourceStore.Filter;
import dev.faultline.inventory.application.ResourceStore.Position;
import dev.faultline.inventory.application.Resources;
import dev.faultline.inventory.application.Resources.Wish;
import dev.faultline.inventory.application.Tombstones;
import dev.faultline.inventory.domain.Kind;
import dev.faultline.inventory.domain.Lifecycle;
import dev.faultline.inventory.domain.Plan;
import dev.faultline.inventory.domain.RelationType;
import dev.faultline.inventory.domain.Resource;
import dev.faultline.inventory.domain.Role;
import dev.faultline.platform.tenancy.TenantContext;
import dev.faultline.platformtest.RoundTrips;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.ErrorResponseException;

@SpringBootTest
@ContextConfiguration(initializers = InventoryServices.class)
@Import(RoundTrips.class)
class ResourceTreeIT {

  private static final long SEED = 20_261_225;
  private static final Position START = new Position("", new UUID(0, 0));

  private final UUID tenant = UUID.randomUUID();
  private int named;

  @Autowired private Resources resources;
  @Autowired private Relations relations;
  @Autowired private Tombstones tombstones;
  @Autowired private JdbcClient database;
  @Autowired private TransactionTemplate transaction;
  @Autowired private RoundTrips trips;

  private record Row(UUID id, @Nullable UUID parent, Kind kind, String name, String dn) {}

  private record Version(int number, Instant from, @Nullable Instant to) {}

  @Test
  void f05T03_renamedSiteTakesEveryChildAlongInOneTransaction() {
    TenantContext.run(
        tenant,
        () -> {
          Resource site = site();
          IntStream.range(0, 200).forEach(number -> element(site));

          Resource renamed = rename(site, "NEW");

          assertThat(rows())
              .filteredOn(row -> row.dn().startsWith(renamed.place().dn()))
              .hasSize(201);
          assertThat(rows()).allSatisfy(row -> assertThat(row.dn()).isEqualTo(pathOf(row, byId())));
          Map<String, Object> written =
              transaction.execute(
                  begun ->
                      database
                          .sql(
                              """
                              select count(*) as rows, count(distinct xmin::text) as writes,
                                     count(distinct valid_from) as times
                                from resource_history where version = 2
                              """)
                          .query()
                          .singleRow());
          assertThat(written)
              .containsEntry("rows", 201L)
              .containsEntry("writes", 1L)
              .containsEntry("times", 1L);
        });
  }

  @Test
  void f05T06_noMoveLeavesACycleAndEveryNameIsThePath() {
    Random random = new Random(SEED);
    TenantContext.run(
        tenant,
        () ->
            transaction.executeWithoutResult(
                begun -> {
                  begun.setRollbackOnly();
                  List<UUID> all = network();
                  Map<UUID, Row> before = byId();
                  int moved = 0;
                  for (int number = 1; number <= 2_000; number++) {
                    UUID one = all.get(random.nextInt(all.size()));
                    UUID parent = all.get(random.nextInt(all.size()));
                    boolean mayMove =
                        !(pathOf(before.get(parent), before) + "/")
                            .startsWith(pathOf(before.get(one), before) + "/");
                    boolean hasMoved = move(one, parent);
                    assertThat(!hasMoved || mayMove).as("move " + number).isTrue();
                    if (hasMoved) {
                      moved++;
                      before = byId();
                      Map<UUID, Row> now = before;
                      assertThat(now.values())
                          .allSatisfy(row -> assertThat(row.dn()).isEqualTo(pathOf(row, now)));
                    }
                  }
                  assertThat(moved).isGreaterThan(200);
                }));
  }

  @Test
  void placesOfThePartsFollowTheMove() {
    TenantContext.run(
        tenant,
        () -> {
          Resource first = site();
          Resource second = site();
          Resource rack = add(Kind.RACK, first);
          Resource element = element(rack);
          Resource card = add(Kind.CARD, element);
          Resource port = add(Kind.PORT, card);
          Resource other = element(second);

          resources.change(rack.id(), 1, new Wish(plan -> plan, Optional.of(second.id())));
          assertThat(resources.get(port.id()).place().siteId()).isEqualTo(second.id());
          assertThat(resources.get(port.id()).place().elementId()).isEqualTo(element.id());
          resources.change(card.id(), 2, new Wish(plan -> plan, Optional.of(other.id())));
          assertThat(resources.get(port.id()).place().elementId()).isEqualTo(other.id());
          assertThat(resources.get(element.id()).place().elementId()).isEqualTo(element.id());
        });
  }

  @Test
  void removedResourceLeavesOneEmptyRecordAfterSevenDays() {
    UUID region = TenantContext.call(tenant, () -> add(Kind.REGION, null)).id();
    TenantContext.run(tenant, () -> resources.remove(region, 1));
    Instant removed = TenantContext.call(tenant, () -> resources.get(region)).removedAt();

    assertThat(bury(removed.plus(Duration.ofDays(7)).minusMillis(1))).isZero();
    assertThat(bury(removed.plus(Duration.ofDays(7)))).isEqualTo(1);
    assertThat(bury(removed.plus(Duration.ofDays(8)))).isZero();

    await()
        .atMost(Duration.ofSeconds(30))
        .untilAsserted(
            () ->
                assertThat(
                        TopicRecords.of("inventory.resource-changed.v1", tenant, region.toString()))
                    .extracting(record -> record.value() == null)
                    .containsExactly(false, false, true));
  }

  private int bury(Instant now) {
    return TenantContext.call(tenant, () -> tombstones.write(now, 500));
  }

  @Test
  void changeThatWaitedForAnotherBeginsAfterIt() throws Exception {
    Resource region = TenantContext.call(tenant, () -> add(Kind.REGION, null));
    Resource site = TenantContext.call(tenant, () -> add(Kind.SITE, region));
    try (ExecutorService others = Executors.newVirtualThreadPerTaskExecutor()) {
      Future<Resource> waiting =
          TenantContext.call(
              tenant,
              () ->
                  transaction.execute(
                      begun -> {
                        rename(region, "FIRST");
                        Future<Resource> second =
                            others.submit(() -> TenantContext.call(tenant, () -> vendor(site, 2)));
                        await().atMost(Duration.ofSeconds(20)).until(this::somebodyWaits);
                        rename(resources.get(region.id()), "SECOND");
                        return second;
                      }));
      assertThat(waiting)
          .failsWithin(Duration.ofSeconds(20))
          .withThrowableThat()
          .withCauseInstanceOf(ErrorResponseException.class);
    }
    TenantContext.run(tenant, () -> vendor(site, 3));

    List<Version> versions = TenantContext.call(tenant, () -> versionsOf(site));

    assertThat(versions).hasSize(4);
    assertThat(versions).filteredOn(version -> version.to() == null).hasSize(1);
    for (int number = 1; number < versions.size(); number++) {
      assertThat(versions.get(number).from())
          .isEqualTo(versions.get(number - 1).to())
          .isAfterOrEqualTo(versions.get(number - 1).from());
    }
  }

  @Test
  void waitingChangeTakesItsTimeWhenItsTurnComes() throws Exception {
    Resource region = TenantContext.call(tenant, () -> add(Kind.REGION, null));
    Resource site = TenantContext.call(tenant, () -> add(Kind.SITE, region));
    try (ExecutorService others = Executors.newVirtualThreadPerTaskExecutor()) {
      Future<Resource> waiting =
          TenantContext.call(
              tenant,
              () ->
                  transaction.execute(
                      begun -> {
                        vendor(resources.get(region.id()), 1);
                        Future<Resource> second =
                            others.submit(() -> TenantContext.call(tenant, () -> vendor(site, 2)));
                        await().atMost(Duration.ofSeconds(20)).until(this::somebodyWaits);
                        vendor(site, 1);
                        return second;
                      }));
      waiting.get(20, TimeUnit.SECONDS);
    }

    List<Version> versions = TenantContext.call(tenant, () -> versionsOf(site));

    assertThat(versions).hasSize(3);
    assertThat(versions.get(2).from()).isAfter(versions.get(1).from());
    assertThat(versions.get(1).to()).isEqualTo(versions.get(2).from());
  }

  @Test
  void f05_oneAndFiftyResourcesNeedTheSameRoundTrips() {
    TenantContext.run(
        tenant,
        () -> {
          Resource small = site();
          Resource large = site();
          element(small);
          IntStream.range(0, 50).forEach(number -> element(large));
          Resource few = add(Kind.TUNNEL, null);
          Resource many = add(Kind.TUNNEL, null);
          relations.create(RelationType.CARRIED_BY, few.id(), add(Kind.OPTICAL_PATH, null).id());
          IntStream.range(0, 50)
              .forEach(
                  number ->
                      relations.create(
                          RelationType.CARRIED_BY, many.id(), add(Kind.OPTICAL_PATH, null).id()));

          same(2, () -> children(small, 1), () -> children(large, 50));
          same(1, () -> page(1), () -> page(50));
          same(2, () -> seen(few, 1), () -> seen(many, 50));
          same(7, () -> rename(small, "SMALL"), () -> rename(large, "LARGE"));
          same(9, () -> resources.remove(few.id(), 1), () -> resources.remove(many.id(), 1));
          assertThat(trips.during(() -> add(Kind.SITE, resources.get(large.place().parentId()))))
              .hasSize(7);
          Resource changed = add(Kind.REGION, null);
          IntStream.rangeClosed(1, 50).forEach(number -> vendor(changed, number));
          same(
              2,
              () -> assertThat(resources.history(changed.id(), 2, 50)).hasSize(1),
              () -> assertThat(resources.history(changed.id(), 51, 50)).hasSize(50));
        });
  }

  private void same(
      int most, RoundTrips.Work<RuntimeException> one, RoundTrips.Work<RuntimeException> fifty) {
    List<String> few = trips.during(one);
    List<String> many = trips.during(fifty);
    assertThat(many).isEqualTo(few).hasSize(most);
  }

  private void children(Resource parent, int expected) {
    assertThat(resources.children(parent.id(), START, 50)).hasSize(expected);
  }

  private void page(int expected) {
    assertThat(resources.page(new Filter(null, null, null, null, null, ""), START, expected))
        .hasSize(expected);
  }

  private void seen(Resource resource, int expected) {
    List<RelationStore.Seen> found = relations.of(resource.id(), null, START.id(), 50);
    assertThat(found).hasSize(expected);
  }

  private boolean somebodyWaits() {
    return database
        .sql("select count(*) > 0 from pg_locks where locktype = 'transactionid' and not granted")
        .query(Boolean.class)
        .single();
  }

  private List<Version> versionsOf(Resource resource) {
    return transaction.execute(
        begun ->
            database
                .sql(
                    """
                    select version, valid_from, valid_to from resource_history
                     where resource_id = ? order by version limit 100
                    """)
                .param(resource.id())
                .query(
                    (row, number) ->
                        new Version(
                            row.getInt(1),
                            row.getTimestamp(2).toInstant(),
                            row.getTimestamp(3) == null ? null : row.getTimestamp(3).toInstant()))
                .list());
  }

  private Resource rename(Resource resource, String name) {
    return resources.change(
        resource.id(),
        resource.version(),
        new Wish(plan -> changed(plan, name, plan.vendor()), Optional.empty()));
  }

  private Resource vendor(Resource resource, int version) {
    return resources.change(
        resource.id(),
        version,
        new Wish(plan -> changed(plan, plan.name(), "Vendor " + version), Optional.empty()));
  }

  private static Plan changed(Plan plan, String name, @Nullable String vendor) {
    return new Plan(
        plan.kind(),
        plan.role(),
        name,
        plan.lifecycle(),
        vendor,
        plan.model(),
        plan.serial(),
        plan.management(),
        plan.planned());
  }

  private boolean move(UUID one, UUID parent) {
    try {
      Resource before = resources.get(one);
      resources.change(one, before.version(), new Wish(plan -> plan, Optional.of(parent)));
      return !parent.equals(before.place().parentId());
    } catch (ErrorResponseException refused) {
      assertThat(refused.getStatusCode().value()).isEqualTo(422);
      return false;
    }
  }

  private List<UUID> network() {
    List<UUID> all = new ArrayList<>();
    for (int region = 0; region < 3; region++) {
      Resource outer = keep(all, add(Kind.REGION, null));
      for (int number = 0; number < 3; number++) {
        Resource site = keep(all, add(Kind.SITE, outer));
        Resource rack = keep(all, add(Kind.RACK, site));
        Resource element = keep(all, element(number == 0 ? site : rack));
        Resource card = keep(all, add(Kind.CARD, element));
        Resource port = keep(all, add(Kind.PORT, number == 1 ? element : card));
        keep(all, add(Kind.INTERFACE, port));
        keep(all, add(Kind.POWER_UNIT, site));
      }
    }
    return all;
  }

  private static Resource keep(List<UUID> all, Resource made) {
    all.add(made.id());
    return made;
  }

  private Resource site() {
    return add(Kind.SITE, add(Kind.REGION, null));
  }

  private Resource element(Resource parent) {
    return add(Kind.MANAGED_ELEMENT, parent);
  }

  private Resource add(Kind kind, @Nullable Resource parent) {
    named++;
    Role role = kind == Kind.MANAGED_ELEMENT ? Role.AGG_ROUTER : null;
    return resources.create(
        new Plan(kind, role, "N" + named, Lifecycle.PLANNED, null, null, null, null, null),
        parent == null ? null : parent.id());
  }

  private List<Row> rows() {
    return transaction.execute(
        begun ->
            database
                .sql("select id, parent_id, kind, name, dn from resource order by dn limit 1000")
                .query(
                    (row, number) ->
                        new Row(
                            row.getObject(1, UUID.class),
                            row.getObject(2, UUID.class),
                            Kind.valueOf(row.getString(3)),
                            row.getString(4),
                            row.getString(5)))
                .list());
  }

  private Map<UUID, Row> byId() {
    Map<UUID, Row> all = new HashMap<>();
    rows().forEach(row -> all.put(row.id(), row));
    return all;
  }

  private static String pathOf(Row row, Map<UUID, Row> all) {
    String path = "";
    int steps = 0;
    for (Row one = row; one != null; one = one.parent() == null ? null : all.get(one.parent())) {
      path = "/" + one.kind().inNames() + "=" + one.name() + path;
      assertThat(++steps).as("a cycle at " + row.name()).isLessThan(20);
    }
    return path.substring(1);
  }
}
