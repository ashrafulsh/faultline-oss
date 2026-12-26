package dev.faultline.inventory.adapter.out.jdbc;

import dev.faultline.inventory.application.MapStore;
import dev.faultline.inventory.domain.RegionMap.Level;
import dev.faultline.inventory.domain.RegionMap.Link;
import dev.faultline.inventory.domain.RegionMap.Point;
import dev.faultline.inventory.domain.RegionMap.Spot;
import dev.faultline.inventory.domain.Role;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
@Transactional
class JdbcMapStore implements MapStore {

  private static final String SITES =
      """
      with spot as (
        select s.id, s.name, count(e.id)::int as elements,
               (array_agg(e.role order by array_position(:roles, e.role)))[1] as role
          from resource s
          left join resource e on e.site_id = s.id and e.kind = 'MANAGED_ELEMENT'
                              and e.lifecycle <> 'removed'
         where s.parent_id = :region and s.kind = 'SITE' and s.lifecycle <> 'removed'
         group by s.id, s.name)
      """;
  private static final String ELEMENTS =
      """
      with spot as (
        select e.id, e.name, 1 as elements, e.role
          from resource s
          join resource e on e.site_id = s.id and e.kind = 'MANAGED_ELEMENT'
                         and e.lifecycle <> 'removed'
         where s.parent_id = :region and s.kind = 'SITE' and s.lifecycle <> 'removed'
           and :roles::text[] is not null)
      """;
  private static final String PLACED =
      """
      select t.id, t.name, t.elements, t.role, p.x, p.y
        from spot t
        left join map_position p on p.region_id = :region and p.level = :level and p.node_id = t.id
       order by t.name, t.id
      """;
  private static final String LINKS =
      """
      with place as (
        select id from resource
         where parent_id = :region and kind = 'SITE' and lifecycle <> 'removed'),
      pair as (
        select f.site_id as from_site, coalesce(f.element_id, f.id) as from_element,
               t.site_id as to_site, coalesce(t.element_id, t.id) as to_element
          from resource_relation r
          join resource f on f.id = r.from_id
          join resource t on t.id = r.to_id
         where (r.type = 'DEPENDS_ON' or r.type = 'CONNECTS' and f.kind = 'PORT')
           and f.site_id in (select id from place) and t.site_id in (select id from place)
        union all
        select a.site_id, a.element_id, b.site_id, b.element_id
          from resource_relation x
          join resource f on f.id = x.from_id and f.kind = 'FIBRE'
          join resource a on a.id = x.to_id
          join resource_relation y on y.from_id = x.from_id and y.type = 'CONNECTS'
                                  and y.to_id > x.to_id
          join resource b on b.id = y.to_id
         where x.type = 'CONNECTS'
           and a.site_id in (select id from place) and b.site_id in (select id from place)),
      line as (
        select case :level when 'site' then from_site else from_element end as one,
               case :level when 'site' then to_site else to_element end as other
          from pair)
      select least(one, other) as low, greatest(one, other) as high, count(*)::int as lines
        from line
       where one <> other
       group by 1, 2
       order by 1, 2
      """;

  private final JdbcClient database;

  JdbcMapStore(JdbcClient database) {
    this.database = database;
  }

  @Override
  public Optional<UUID> region(String name) {
    return database
        .sql(
            """
            select id from resource
             where kind = 'REGION' and name = ? and lifecycle <> 'removed' limit 1
            """)
        .param(name)
        .query(UUID.class)
        .optional();
  }

  @Override
  public List<Spot> spots(UUID region, Level level, int most) {
    return database
        .sql((level == Level.SITE ? SITES : ELEMENTS) + PLACED + "limit :most")
        .param("region", region)
        .param("level", level.word())
        .param("roles", roles())
        .param("most", most)
        .query(JdbcMapStore::spot)
        .list();
  }

  private static String[] roles() {
    return Arrays.stream(Role.values()).map(Role::name).toArray(String[]::new);
  }

  private static Spot spot(ResultSet row, int number) throws SQLException {
    String role = row.getString("role");
    Integer x = row.getObject("x", Integer.class);
    return new Spot(
        row.getObject("id", UUID.class),
        row.getString("name"),
        role == null ? null : Role.valueOf(role),
        row.getInt("elements"),
        x == null ? null : new Point(x, row.getInt("y")));
  }

  @Override
  public List<Link> links(UUID region, Level level) {
    return database
        .sql(LINKS + "limit 20000")
        .param("region", region)
        .param("level", level.word())
        .query(
            (row, number) ->
                new Link(
                    row.getObject("low", UUID.class),
                    row.getObject("high", UUID.class),
                    row.getInt("lines")))
        .list();
  }

  @Override
  public void keep(UUID tenant, UUID region, Level level, List<Spot> placed) {
    database
        .sql(
            """
            insert into map_position (tenant_id, region_id, level, node_id, x, y)
            select :tenant, :region, :level, n.id, n.x, n.y
              from unnest(:ids::uuid[], :xs::int[], :ys::int[]) as n (id, x, y)
            on conflict do nothing
            """)
        .param("tenant", tenant)
        .param("region", region)
        .param("level", level.word())
        .param("ids", placed.stream().map(Spot::id).toArray(UUID[]::new))
        .param("xs", placed.stream().map(spot -> spot.point().x()).toArray(Integer[]::new))
        .param("ys", placed.stream().map(spot -> spot.point().y()).toArray(Integer[]::new))
        .update();
  }
}
