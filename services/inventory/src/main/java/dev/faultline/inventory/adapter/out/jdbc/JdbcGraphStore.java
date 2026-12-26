package dev.faultline.inventory.adapter.out.jdbc;

import dev.faultline.inventory.application.GraphStore;
import dev.faultline.inventory.domain.Graph;
import dev.faultline.inventory.domain.Graph.Cut;
import dev.faultline.inventory.domain.Graph.Direction;
import dev.faultline.inventory.domain.Graph.Edge;
import dev.faultline.inventory.domain.Graph.Step;
import dev.faultline.inventory.domain.Node;
import dev.faultline.inventory.domain.Node.Ref;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Repository
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
class JdbcGraphStore implements GraphStore {

  private static final int MOST_NODES = 5_000;
  private static final int MOST_EDGES = 50_000;
  private static final int MOST_LEVELS = 9;
  private static final int MOST_VISITS = MOST_NODES * MOST_LEVELS + 1;
  private static final String STEPS =
      """
      select r.level, coalesce(p.id, s.id) as id, coalesce(p.name, s.name) as name,
             coalesce(p.kind, s.kind) as kind, s.id is not null as is_service
        from (select id, min(level) as level
                from (select id, level from walk limit :visits) seen
               group by id
               union all
              select :start::uuid, 0) r
        left join resource p on p.id = r.id and p.lifecycle <> 'removed'
        left join service s on s.id = r.id
       where p.id is not null or s.id is not null
       order by r.level, id
      """;
  private static final String UPSTREAM =
      """
      with recursive walk (id, level) as (
        select e.provider, 1 from v_edge e where e.dependent = :start
        union
        select e.provider, w.level + 1
          from walk w join v_edge e on e.dependent = w.id
         where w.level <= :depth)
      """;
  private static final String DOWNSTREAM =
      """
      with recursive walk (id, level) as (
        select e.dependent, 1 from v_edge e where e.provider = :start
        union
        select e.dependent, w.level + 1
          from walk w join v_edge e on e.provider = w.id
         where w.level <= :depth)
      """;

  private final JdbcClient database;

  JdbcGraphStore(JdbcClient database) {
    this.database = database;
  }

  @Override
  public long version() {
    return database
        .sql("select coalesce(max(version), 0) from topology_version limit 1")
        .query(Long.class)
        .single();
  }

  @Override
  public Optional<Graph> walk(Ref from, Direction direction, int depth, long version) {
    List<Step> found =
        database
            .sql((direction == Direction.UPSTREAM ? UPSTREAM : DOWNSTREAM) + STEPS + "limit :most")
            .param("start", from.id())
            .param("depth", depth)
            .param("visits", MOST_VISITS)
            .param("most", MOST_NODES + 2)
            .query((row, number) -> new Step(JdbcServiceStore.node(row), row.getInt("level")))
            .list();
    if (found.isEmpty() || !found.getFirst().node().ref().equals(from)) {
      return Optional.empty();
    }
    Node start = found.getFirst().node();
    List<Step> reached =
        found.stream().skip(1).filter(step -> step.level() <= depth).limit(MOST_NODES).toList();
    List<Edge> edges = between(from, reached);
    Cut cut = edges.size() > MOST_EDGES ? Cut.EDGES : cut(found, depth);
    return Optional.of(
        new Graph(start, reached, edges.stream().limit(MOST_EDGES).toList(), depth, cut, version));
  }

  private static @Nullable Cut cut(List<Step> found, int depth) {
    if (found.stream().filter(step -> step.level() <= depth).count() > MOST_NODES + 1) {
      return Cut.NODES;
    }
    return found.getLast().level() > depth ? Cut.DEPTH : null;
  }

  private List<Edge> between(Ref start, List<Step> reached) {
    if (reached.isEmpty()) {
      return List.of();
    }
    UUID[] ids =
        Stream.concat(Stream.of(start.id()), reached.stream().map(step -> step.node().id()))
            .distinct()
            .toArray(UUID[]::new);
    return database
        .sql(
            """
            select dependent, provider, reason, group_id, min_up
              from v_edge
             where dependent = any(:ids) and provider = any(:ids)
             order by dependent, provider, reason
             limit 50001
            """)
        .param("ids", ids)
        .query(
            (row, number) ->
                new Edge(
                    row.getObject("dependent", UUID.class),
                    row.getObject("provider", UUID.class),
                    row.getString("reason"),
                    row.getObject("group_id", UUID.class),
                    row.getInt("min_up")))
        .list();
  }
}
