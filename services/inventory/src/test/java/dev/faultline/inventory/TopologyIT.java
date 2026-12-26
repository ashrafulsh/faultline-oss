package dev.faultline.inventory;

import static dev.faultline.inventory.Calls.RESOURCES;
import static dev.faultline.inventory.domain.Graph.Direction.DOWNSTREAM;
import static dev.faultline.inventory.domain.Graph.Direction.UPSTREAM;
import static dev.faultline.platformtest.LocalService.REDIS;
import static dev.faultline.platformtest.TestIdentity.OSTREL;
import static dev.faultline.platformtest.TestIdentity.VELDMARK;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import dev.faultline.inventory.Calls.Answer;
import dev.faultline.inventory.application.Dependencies;
import dev.faultline.inventory.application.GraphStore;
import dev.faultline.inventory.application.Maps;
import dev.faultline.inventory.application.Relations;
import dev.faultline.inventory.application.Resources;
import dev.faultline.inventory.application.Resources.Wish;
import dev.faultline.inventory.application.Services;
import dev.faultline.inventory.application.Topology;
import dev.faultline.inventory.domain.Criticality;
import dev.faultline.inventory.domain.Graph;
import dev.faultline.inventory.domain.Graph.Cut;
import dev.faultline.inventory.domain.Graph.Edge;
import dev.faultline.inventory.domain.Kind;
import dev.faultline.inventory.domain.Lifecycle;
import dev.faultline.inventory.domain.Need;
import dev.faultline.inventory.domain.Node.Ref;
import dev.faultline.inventory.domain.Node.Type;
import dev.faultline.inventory.domain.Plan;
import dev.faultline.inventory.domain.RegionMap;
import dev.faultline.inventory.domain.RegionMap.Level;
import dev.faultline.inventory.domain.RegionMap.Spot;
import dev.faultline.inventory.domain.RelationType;
import dev.faultline.inventory.domain.Role;
import dev.faultline.inventory.domain.ServiceKind;
import dev.faultline.inventory.domain.ServicePlan;
import dev.faultline.inventory.domain.ServiceState;
import dev.faultline.platform.tenancy.TenantContext;
import dev.faultline.platformtest.RoundTrips;
import dev.faultline.platformtest.TestIdentity;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureRestTestClient;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.Environment;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.client.RestTestClient;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.ErrorResponseException;

@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@AutoConfigureRestTestClient
@ContextConfiguration(initializers = InventoryServices.class)
@Import(RoundTrips.class)
class TopologyIT {

  private static final String TOPOLOGY = "/api/inventory/v1/topology/RESOURCE/";
  private static final String STAR =
      """
      insert into resource
        (id, tenant_id, kind, name, dn, lifecycle, version, created_at, updated_at)
      select gen_random_uuid(), :tenant, 'TUNNEL', 'T' || number, 'Tunnel=T' || number, 'planned',
             1, now(), now()
        from generate_series(1, :count) number
      """;
  private static final String LEAVES =
      """
      insert into resource_relation (id, tenant_id, type, from_id, to_id, version, created_at)
      select gen_random_uuid(), :tenant, 'CARRIED_BY', id, :middle, 1, now()
        from resource where kind = 'TUNNEL'
      """;

  private static final String MESH =
      """
      insert into resource_relation (id, tenant_id, type, from_id, to_id, version, created_at)
      select gen_random_uuid(), :tenant, 'CARRIED_BY', upper.id, lower.id, 1, now()
        from (select id, row_number() over (order by id) as place
                from resource where kind = 'TUNNEL') lower
        join (select id, row_number() over (order by id) as place
                from resource where kind = 'TUNNEL') upper
          on lower.place <= 225 and upper.place > :after and upper.place <= :after + 45
      """;

  private static final String CHAIN =
      """
      insert into resource_relation (id, tenant_id, type, from_id, to_id, version, created_at)
      select gen_random_uuid(), :tenant, 'CARRIED_BY', id, below, 1, now()
        from (select id, lag(id) over (order by id) as below
                from resource where kind = 'TUNNEL') link
       where below is not null
      """;

  private static final String CROWD =
      """
      insert into resource
        (id, tenant_id, kind, role, name, dn, parent_id, site_id, lifecycle, version, created_at,
         updated_at)
      select gen_random_uuid(), :tenant, 'MANAGED_ELEMENT', 'OLT', 'E' || number,
             :dn || '/ManagedElement=E' || number, :site, :site, 'planned', 1, now(), now()
        from generate_series(1, 800) number
      """;

  private final UUID tenant = UUID.randomUUID();
  private final RestTestClient client;
  private int named;

  @Autowired private Resources resources;
  @Autowired private Relations relations;
  @Autowired private Services services;
  @Autowired private Dependencies dependencies;
  @Autowired private Topology topology;
  @Autowired private Maps maps;
  @Autowired private StringRedisTemplate redis;
  @Autowired private JdbcClient database;
  @Autowired private TransactionTemplate transaction;
  @Autowired private RoundTrips trips;
  @Autowired private Environment environment;
  @MockitoSpyBean private GraphStore store;

  @Autowired
  TopologyIT(RestTestClient client) {
    this.client = client;
  }

  @AfterEach
  void cacheIsBack() {
    REDIS.resume();
  }

  @Test
  void f06T02_ringIsWalkedOnce() {
    TenantContext.run(
        tenant,
        () -> {
          UUID a = add(Kind.FIBRE);
          UUID b = add(Kind.FIBRE);
          UUID c = add(Kind.FIBRE);
          needs(a, 1, b);
          needs(b, 1, c);
          needs(c, 1, a);

          Graph graph = topology.around(resource(a), UPSTREAM, 8);

          assertThat(ids(graph)).containsExactly(b, c, a);
          assertThat(graph.cut()).isNull();
          assertThat(graph.edges()).hasSize(3);
          assertThat(graph.nodes()).extracting(Graph.Step::level).containsExactly(1, 2, 3);
        });
  }

  @Test
  void f06T03_chainIsCutAtTheDepth() {
    TenantContext.run(
        tenant,
        () -> {
          List<UUID> chain = IntStream.range(0, 10).mapToObj(number -> add(Kind.FIBRE)).toList();
          IntStream.range(0, 9)
              .forEach(number -> needs(chain.get(number), 1, chain.get(number + 1)));

          Graph cut = topology.around(resource(chain.getFirst()), UPSTREAM, 8);
          Graph whole = topology.around(resource(chain.get(1)), UPSTREAM, 8);

          assertThat(ids(cut)).isEqualTo(chain.subList(1, 9));
          assertThat(cut.cut()).isEqualTo(Cut.DEPTH);
          assertThat(ids(whole)).isEqualTo(chain.subList(2, 10));
          assertThat(whole.cut()).isNull();
          assertThat(ids(topology.around(resource(chain.get(9)), DOWNSTREAM, 2)))
              .containsExactly(chain.get(8), chain.get(7));
        });
  }

  @Test
  void f06T04_routerCarriesItsRadiosAndTheServicesOnThem() {
    TenantContext.run(
        tenant,
        () -> {
          UUID site = site();
          UUID router = element(site, Role.AGG_ROUTER);
          UUID other = element(site, Role.AGG_ROUTER);
          UUID fibre = add(Kind.FIBRE);
          needs(router, 1, fibre);
          List<UUID> radios =
              IntStream.range(0, 7).mapToObj(number -> element(site, Role.GNODEB)).toList();
          radios.subList(0, 6).forEach(radio -> needs(radio, 1, router));
          needs(radios.get(6), 1, router, other);
          UUID emergency = service("EMERG", 4, radios.toArray(UUID[]::new));
          UUID bakery = service("BIZ", 1, router);

          Graph carried = topology.around(resource(router), DOWNSTREAM, 4);

          assertThat(ids(carried)).containsAll(radios).contains(emergency, bakery).hasSize(9);
          assertThat(carried.edges())
              .filteredOn(edge -> edge.dependent().equals(emergency))
              .hasSize(7)
              .allMatch(edge -> edge.minUp() == 4);
          assertThat(ids(topology.around(resource(fibre), DOWNSTREAM, 4)))
              .contains(router, emergency);
          assertThat(ids(topology.around(new Ref(Type.SERVICE, emergency), UPSTREAM, 3)))
              .contains(router, other, fibre);
        });
  }

  @Test
  void f06T10_elementWithTwoPowerUnitsNeedsOneOfThem() {
    TenantContext.run(
        tenant,
        () -> {
          UUID site = site();
          UUID first = add(Kind.POWER_UNIT, site);
          UUID second = add(Kind.POWER_UNIT, site);
          UUID router = element(site, Role.AGG_ROUTER);
          relations.create(RelationType.POWERED_BY, router, first);
          relations.create(RelationType.POWERED_BY, router, second);

          Graph up = topology.around(resource(router), UPSTREAM, 1);

          assertThat(ids(topology.around(resource(first), DOWNSTREAM, 1))).containsExactly(router);
          assertThat(ids(topology.around(resource(second), DOWNSTREAM, 1))).containsExactly(router);
          assertThat(ids(up)).containsExactlyInAnyOrder(first, second);
          assertThat(up.edges())
              .hasSize(2)
              .allMatch(edge -> edge.minUp() == 1 && edge.reason().equals("POWERED_BY"));
          assertThat(up.edges()).extracting(Edge::groupId).containsOnly(router);
        });
  }

  @Test
  void partsNeedWhatTheyStandInButNoSiteAndPortsTheirFibre() {
    TenantContext.run(
        tenant,
        () -> {
          UUID site = site();
          UUID router = element(site, Role.AGG_ROUTER);
          UUID port = add(Kind.PORT, router);
          UUID line = add(Kind.INTERFACE, port);
          UUID far = add(Kind.PORT, element(site, Role.AGG_ROUTER));
          UUID fibre = add(Kind.FIBRE);
          relations.create(RelationType.CONNECTS, port, fibre);
          relations.create(RelationType.CONNECTS, fibre, far);
          UUID tunnel = add(Kind.TUNNEL);
          relations.create(RelationType.CARRIED_BY, tunnel, fibre);

          assertThat(ids(topology.around(resource(line), UPSTREAM, 8)))
              .containsExactlyInAnyOrder(port, router, fibre);
          assertThat(ids(topology.around(resource(fibre), DOWNSTREAM, 1)))
              .containsExactlyInAnyOrder(port, far, tunnel);
          assertThat(ids(topology.around(resource(site), DOWNSTREAM, 8))).isEmpty();
          assertThat(ids(topology.around(resource(router), DOWNSTREAM, 8)))
              .containsExactlyInAnyOrder(port, line);
          resources.remove(line, 1);
          assertThat(ids(topology.around(resource(port), DOWNSTREAM, 8))).isEmpty();
          assertThatThrownBy(() -> topology.around(resource(line), DOWNSTREAM, 8))
              .isInstanceOf(ErrorResponseException.class);
        });
  }

  @Test
  void f06T05_everyChangeOfTheNetworkMakesANewVersion() {
    TenantContext.run(
        tenant,
        () -> {
          UUID a = add(Kind.FIBRE);
          UUID b = add(Kind.FIBRE);
          Graph before = topology.around(resource(a), UPSTREAM, 4);
          assertThat(topology.around(resource(a), UPSTREAM, 4)).isEqualTo(before);
          verify(store, times(1)).walk(eq(resource(a)), any(), anyInt(), anyLong());

          needs(a, 1, b);
          Graph after = topology.around(resource(a), UPSTREAM, 4);

          assertThat(after.topoVersion()).isGreaterThan(before.topoVersion());
          assertThat(ids(before)).isEmpty();
          assertThat(ids(after)).containsExactly(b);
          resources.change(b, 1, new Wish(TopologyIT::renamed, Optional.empty()));
          assertThat(topology.around(resource(a), UPSTREAM, 4).nodes().getFirst().node().name())
              .isEqualTo("renamed");
          assertThat(redis.getExpire(key(a, before.topoVersion()), TimeUnit.SECONDS))
              .isBetween(200L, 300L);
        });
  }

  @Test
  void f06T06_fiftyReadersOfAColdKeyAskTheDatabaseOnce() throws Exception {
    UUID a = TenantContext.call(tenant, () -> add(Kind.FIBRE));
    CountDownLatch begin = new CountDownLatch(1);
    try (ExecutorService readers = Executors.newVirtualThreadPerTaskExecutor()) {
      Callable<Graph> read =
          () -> {
            begin.await();
            return TenantContext.call(tenant, () -> topology.around(resource(a), DOWNSTREAM, 4));
          };
      List<Future<Graph>> answers =
          IntStream.range(0, 50).mapToObj(number -> readers.submit(read)).toList();
      begin.countDown();
      for (Future<Graph> answer : answers) {
        assertThat(answer.get(30, TimeUnit.SECONDS).start().id()).isEqualTo(a);
      }
    }
    verify(store, times(1)).walk(any(), any(), anyInt(), anyLong());
  }

  @Test
  void f06T07_anotherOperatorFindsNothing() {
    Calls engineer = calls(VELDMARK);
    String id =
        engineer
            .made(Map.of("kind", "FIBRE", "name", "F-" + UUID.randomUUID()))
            .get("id")
            .asString();
    String path = TOPOLOGY + id + "?direction=upstream";

    Answer own = engineer.get(path);
    Answer foreign = calls(OSTREL).get(path);

    assertThat(own.status()).as(own.body().toString()).isEqualTo(200);
    assertThat(own.body().get("start").get("id").asString()).isEqualTo(id);
    assertThat(own.body().get("depth").asInt()).isEqualTo(4);
    assertThat(foreign.status()).isEqualTo(404);
    UUID start = UUID.fromString(id);
    long ours = own.body().get("topoVersion").asLong();
    long theirs = TenantContext.call(OSTREL, () -> store.version());
    assertThat(redis.hasKey(key(VELDMARK, start, ours))).isTrue();
    assertThat(redis.hasKey(key(OSTREL, start, theirs))).isFalse();
  }

  @Test
  void depthAndDirectionHaveLimits() {
    Calls engineer = calls(VELDMARK);
    String path = TOPOLOGY + UUID.randomUUID();

    assertThat(engineer.get(path + "?direction=upstream&depth=99").status()).isEqualTo(400);
    assertThat(engineer.get(path + "?direction=upstream&depth=0").status()).isEqualTo(400);
    assertThat(engineer.get(path + "?direction=sideways").status()).isEqualTo(400);
    assertThat(engineer.get(path).status()).isEqualTo(400);
    assertThat(engineer.get(path + "?direction=upstream&depth=8").status()).isEqualTo(404);
    assertThat(engineer.get(RESOURCES + "/" + UUID.randomUUID() + "/dependencies").status())
        .isEqualTo(404);
  }

  @Test
  void largeStarIsCutAtFiveThousandNodes() {
    TenantContext.run(
        tenant,
        () -> {
          UUID middle = add(Kind.FIBRE);
          star(middle, 5_000);
          assertThat(topology.around(resource(middle), DOWNSTREAM, 8).cut()).isNull();
          transaction.executeWithoutResult(
              begun ->
                  database
                      .sql("delete from resource_relation where to_id = ?")
                      .param(middle)
                      .update());
          star(middle, 1_000);

          Graph graph = topology.around(resource(middle), DOWNSTREAM, 8);

          assertThat(graph.nodes()).hasSize(5_000);
          assertThat(graph.edges()).hasSize(5_000);
          assertThat(graph.cut()).isEqualTo(Cut.NODES);
        });
  }

  @Test
  void moreThanFiftyThousandEdgesAreCutAndSaid() {
    TenantContext.run(
        tenant,
        () -> {
          UUID middle = add(Kind.FIBRE);
          star(middle, 450);
          IntStream.range(5, 10).forEach(part -> mesh(45 * part));

          Graph graph = topology.around(resource(middle), DOWNSTREAM, 2);

          assertThat(graph.nodes()).hasSize(450);
          assertThat(graph.edges()).hasSize(50_000);
          assertThat(graph.cut()).isEqualTo(Cut.EDGES);
        });
  }

  @Test
  void regionIsDrawnOnceAndNothingMovesAfterwards() {
    TenantContext.run(
        tenant,
        () -> {
          UUID region = add(Kind.REGION);
          String name = resources.get(region).plan().name();
          assertThat(maps.of(name, Level.ELEMENT).spots()).isEmpty();
          UUID site = add(Kind.SITE, region);
          UUID far = add(Kind.SITE, region);
          UUID core = element(site, Role.CORE_ROUTER);
          UUID router = element(far, Role.AGG_ROUTER);
          UUID radio = element(far, Role.GNODEB);
          UUID fibre = add(Kind.FIBRE);
          relations.create(RelationType.CONNECTS, fibre, add(Kind.PORT, core));
          relations.create(RelationType.CONNECTS, fibre, add(Kind.PORT, router));
          needs(router, 1, fibre);
          needs(radio, 1, router);
          element(site(), Role.OLT);

          RegionMap drawn = maps.of(name, Level.ELEMENT);

          assertThat(drawn.spots())
              .extracting(Spot::id)
              .containsExactlyInAnyOrder(core, router, radio);
          assertThat(drawn.links())
              .extracting(link -> Set.of(link.from(), link.to()))
              .containsExactlyInAnyOrder(Set.of(core, router), Set.of(router, radio));
          UUID second = element(site, Role.OLT);
          relations.create(RelationType.CONNECTS, add(Kind.PORT, second), add(Kind.PORT, router));
          assertThat(maps.of(name, Level.ELEMENT).links())
              .extracting(link -> Set.of(link.from(), link.to()))
              .contains(Set.of(second, router))
              .hasSize(3);
          assertThat(maps.of(name, Level.ELEMENT).spots())
              .containsAll(drawn.spots())
              .anySatisfy(spot -> assertThat(spot.id()).isEqualTo(second));
          RegionMap sites = maps.of(name, Level.SITE);
          assertThat(sites.isGrouped()).isFalse();
          assertThat(sites.spots())
              .extracting(Spot::id, Spot::elements, Spot::role)
              .containsExactlyInAnyOrder(
                  tuple(site, 2, Role.CORE_ROUTER), tuple(far, 2, Role.AGG_ROUTER));
          assertThat(sites.links()).hasSize(1);
          assertThat(maps.of(name, Level.SITE)).isEqualTo(sites);
          assertThat(trips.during(() -> maps.of(name, Level.SITE))).hasSize(3);
        });
  }

  @Test
  void largeRegionIsDrawnBySite() {
    TenantContext.run(
        tenant,
        () -> {
          UUID region = add(Kind.REGION);
          UUID site = add(Kind.SITE, region);
          element(site, Role.OLT);
          transaction.executeWithoutResult(
              begun ->
                  database
                      .sql(CROWD)
                      .param("tenant", tenant)
                      .param("site", site)
                      .param("dn", resources.get(site).place().dn())
                      .update());

          RegionMap map = maps.of(resources.get(region).plan().name(), Level.ELEMENT);

          assertThat(map.isGrouped()).isTrue();
          assertThat(map.level()).isEqualTo(Level.SITE);
          assertThat(map.spots()).extracting(Spot::elements).containsExactly(801);
        });
  }

  @Test
  void mapIsOnlyForOwnRegions() {
    Calls engineer = calls(VELDMARK);
    String name = "R-" + UUID.randomUUID();
    engineer.made(Map.of("kind", "REGION", "name", name));
    String path = "/api/inventory/v1/topology/map?region=";

    Answer map = engineer.get(path + name);

    assertThat(map.status()).as(map.body().toString()).isEqualTo(200);
    assertThat(map.body().get("level").asString()).isEqualTo("element");
    assertThat(map.body().get("nodes")).isEmpty();
    assertThat(calls(OSTREL).get(path + name).status()).isEqualTo(404);
    assertThat(engineer.get(path + name + "&level=street").status()).isEqualTo(400);
    assertThat(engineer.get(path).status()).isEqualTo(400);
  }

  @Test
  void withoutTheCacheTheAnswerIsShorterAndSaysSo() {
    TenantContext.run(
        tenant,
        () -> {
          List<UUID> chain = IntStream.range(0, 7).mapToObj(number -> add(Kind.FIBRE)).toList();
          IntStream.range(0, 6)
              .forEach(number -> needs(chain.get(number), 1, chain.get(number + 1)));
          REDIS.pause();

          Graph graph = topology.around(resource(chain.getFirst()), UPSTREAM, 8);

          assertThat(ids(graph)).isEqualTo(chain.subList(1, 5));
          assertThat(graph.depth()).isEqualTo(4);
          assertThat(graph.cut()).isEqualTo(Cut.DEPTH);
          REDIS.resume();
        });
  }

  @Test
  void unreadableEntryIsMadeAgain() {
    TenantContext.run(
        tenant,
        () -> {
          UUID a = add(Kind.FIBRE);
          Graph graph = topology.around(resource(a), UPSTREAM, 4);
          redis.opsForValue().set(key(a, graph.topoVersion()), "nonsense");

          assertThat(topology.around(resource(a), UPSTREAM, 4)).isEqualTo(graph);
        });
  }

  @Test
  void f06_oneAndFiftyProvidersNeedTheSameRoundTrips() {
    TenantContext.run(
        tenant,
        () -> {
          UUID site = site();
          UUID[] radios =
              IntStream.range(0, 50)
                  .mapToObj(number -> element(site, Role.GNODEB))
                  .toArray(UUID[]::new);
          UUID small = add(Kind.FIBRE);
          UUID large = add(Kind.FIBRE);
          UUID light = service("LIGHT", 1, small);
          UUID heavy = service("HEAVY", 1, small);
          Need one = new Need("other", 1, List.of(resource(radios[0])));
          Need fifty =
              new Need("other", 1, Arrays.stream(radios).map(TopologyIT::resource).toList());

          same(
              9,
              () -> dependencies.set(resource(small), 1, List.of(one)),
              () -> dependencies.set(resource(large), 1, List.of(fifty)));
          same(
              10,
              () -> dependencies.set(new Ref(Type.SERVICE, light), 2, List.of(one)),
              () -> dependencies.set(new Ref(Type.SERVICE, heavy), 2, List.of(fifty)));
          same(
              3,
              () -> topology.around(resource(small), UPSTREAM, 4),
              () -> topology.around(resource(large), UPSTREAM, 4));
        });
  }

  @Test
  void f06T09_smallAnswerDoesNotReadTheWholeNetwork() throws SQLException {
    TenantContext.call(
        tenant,
        () -> {
          transaction.executeWithoutResult(
              begun -> {
                database.sql(STAR).param("tenant", tenant).param("count", 5_000).update();
                database.sql(CHAIN).param("tenant", tenant).update();
              });
          UUID first = add(Kind.FIBRE);
          UUID second = add(Kind.FIBRE);
          UUID third = add(Kind.FIBRE);
          needs(second, 1, first);
          needs(third, 1, second);
          letPostgresLearn();

          assertThat(rowsReadBy(() -> store.walk(resource(first), DOWNSTREAM, 4, 1)))
              .isLessThan(100);
          assertThat(rowsReadBy(() -> store.walk(resource(third), UPSTREAM, 4, 1))).isLessThan(100);
          return null;
        });
  }

  private void letPostgresLearn() throws SQLException {
    try (Connection owner =
            DriverManager.getConnection(
                environment.getRequiredProperty("spring.datasource.url"),
                environment.getRequiredProperty("spring.flyway.user"),
                environment.getRequiredProperty("spring.flyway.password"));
        Statement statement = owner.createStatement()) {
      statement.execute("analyze resource, resource_relation");
    }
  }

  private long rowsReadBy(Runnable work) {
    return transaction.execute(
        begun -> {
          long before = rowsRead();
          work.run();
          return rowsRead() - before;
        });
  }

  private long rowsRead() {
    return database
        .sql(
            """
            select sum(seq_tup_read + coalesce(idx_tup_fetch, 0)) from pg_stat_xact_user_tables
             where relname in ('resource', 'resource_relation')
            """)
        .query(Long.class)
        .single();
  }

  private void same(
      int most, RoundTrips.Work<RuntimeException> one, RoundTrips.Work<RuntimeException> fifty) {
    List<String> few = trips.during(one);
    List<String> many = trips.during(fifty);
    assertThat(many).hasSameSizeAs(few).hasSizeLessThanOrEqualTo(most);
  }

  private void star(UUID middle, int count) {
    transaction.executeWithoutResult(
        begun -> {
          int before =
              database
                  .sql("select count(*) from resource where kind = 'TUNNEL'")
                  .query(Integer.class)
                  .single();
          database
              .sql(STAR.replace("generate_series(1, :count)", "generate_series(:first, :count)"))
              .param("tenant", tenant)
              .param("first", before + 1)
              .param("count", before + count)
              .update();
          database.sql(LEAVES).param("tenant", tenant).param("middle", middle).update();
          rise();
        });
  }

  private void mesh(int after) {
    transaction.executeWithoutResult(
        begun -> {
          database.sql(MESH).param("tenant", tenant).param("after", after).update();
          rise();
        });
  }

  private void rise() {
    database
        .sql("update topology_version set version = version + 1 where tenant_id = ?")
        .param(tenant)
        .update();
  }

  private Calls calls(UUID operator) {
    return new Calls(client, TestIdentity.shared().staff(operator, "network_engineer"));
  }

  private String key(UUID from, long version) {
    return key(tenant, from, version);
  }

  private static String key(UUID operator, UUID from, long version) {
    return "fl:" + operator + ":inv:graph:resource-" + from + ":upstream:4:" + version;
  }

  private UUID service(String name, int minUp, UUID... providers) {
    UUID id =
        services
            .create(
                new ServicePlan(
                    name,
                    "VLD-" + name,
                    ServiceKind.CUSTOMER,
                    Criticality.EMERGENCY,
                    ServiceState.ACTIVE,
                    null))
            .id();
    dependencies.set(
        new Ref(Type.SERVICE, id),
        1,
        List.of(
            new Need("all", minUp, Arrays.stream(providers).map(TopologyIT::resource).toList())));
    return id;
  }

  private void needs(UUID dependent, int minUp, UUID... providers) {
    int version = resources.get(dependent).version();
    dependencies.set(
        resource(dependent),
        version,
        List.of(
            new Need(
                "uplink", minUp, Arrays.stream(providers).map(TopologyIT::resource).toList())));
  }

  private UUID site() {
    return add(Kind.SITE, add(Kind.REGION));
  }

  private UUID element(UUID site, Role role) {
    return resources.create(plan(Kind.MANAGED_ELEMENT, role), site).id();
  }

  private UUID add(Kind kind) {
    return resources.create(plan(kind, null), null).id();
  }

  private UUID add(Kind kind, UUID parent) {
    return resources.create(plan(kind, null), parent).id();
  }

  private Plan plan(Kind kind, @Nullable Role role) {
    return new Plan(
        kind, role, kind + "-" + named++, Lifecycle.PLANNED, null, null, null, null, null);
  }

  private static Plan renamed(Plan plan) {
    return new Plan(
        plan.kind(), plan.role(), "renamed", plan.lifecycle(), null, null, null, null, null);
  }

  private static Ref resource(UUID id) {
    return new Ref(Type.RESOURCE, id);
  }

  private static List<UUID> ids(Graph graph) {
    return new ArrayList<>(graph.nodes().stream().map(step -> step.node().id()).toList());
  }
}
