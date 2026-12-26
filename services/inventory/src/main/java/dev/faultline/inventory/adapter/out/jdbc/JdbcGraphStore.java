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
  private static final String WALK =
      """
      select r.level, coalesce(p.id, s.id) as id, coalesce(p.name, s.name) as name,
             coalesce(p.kind, s.kind) as kind, s.id is not null as is_service
        from (select w.id, w.level from walk_graph(:start, :towards, :depth, :most) w
               union all
              select :start::uuid, 0) r
        left join lateral (select x.id, x.name, x.kind from resource x
                            where x.id = r.id and x.lifecycle <> 'removed' offset 0) p on true
        left join lateral (select y.id, y.name, y.kind from service y
                            where y.id = r.id offset 0) s on true
       where p.id is not null or s.id is not null
       order by r.level, id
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
            .sql(WALK + "limit :most")
            .param("start", from.id())
            .param("towards", direction.name())
            .param("depth", depth)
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
