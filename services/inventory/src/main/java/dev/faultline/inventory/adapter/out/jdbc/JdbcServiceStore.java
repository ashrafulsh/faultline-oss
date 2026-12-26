package dev.faultline.inventory.adapter.out.jdbc;

import dev.faultline.inventory.application.ResourceStore.Position;
import dev.faultline.inventory.application.ServiceStore;
import dev.faultline.inventory.domain.Criticality;
import dev.faultline.inventory.domain.Group;
import dev.faultline.inventory.domain.Node;
import dev.faultline.inventory.domain.Node.Ref;
import dev.faultline.inventory.domain.Node.Type;
import dev.faultline.inventory.domain.Service;
import dev.faultline.inventory.domain.ServiceKind;
import dev.faultline.inventory.domain.ServicePlan;
import dev.faultline.inventory.domain.ServiceState;
import dev.faultline.platform.Uuid7;
import dev.faultline.platform.audit.Caller;
import dev.faultline.platform.web.Problems;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

@Repository
@Transactional
class JdbcServiceStore implements ServiceStore {

  private record Snapshot(ServicePlan plan, List<Group> groups) {}

  private record Member(UUID group, String name, int minUp, Node provider) {}

  private static final String SERVICE =
      """
      select id, name, code, kind, criticality, state, customer_ref, version, created_at, updated_at
        from service
      """;
  private static final String BEHIND_EVERY_LETTER = "\uDBFF\uDFFF";

  private final JdbcClient database;
  private final JsonMapper json;

  JdbcServiceStore(JdbcClient database, JsonMapper json) {
    this.database = database;
    this.json = json;
  }

  @Override
  public List<Service> page(Filter filter, Position after, int most) {
    return database
        .sql(
            SERVICE
                + """
                   where (:kind::text is null or kind = :kind)
                     and (:criticality::text is null or criticality = :criticality)
                     and (:state::text is null or state = :state)
                     and (:first::text = '' or name >= :first and name < :last
                          or code >= :first and code < :last)
                     and (name, id) > (:name, :id::uuid)
                   order by name, id
                   limit :most
                  """)
        .param("kind", filter.kind() == null ? null : filter.kind().name())
        .param("criticality", filter.criticality() == null ? null : filter.criticality().word())
        .param("state", filter.state() == null ? null : filter.state().word())
        .param("first", filter.begins())
        .param("last", filter.begins() + BEHIND_EVERY_LETTER)
        .param("name", after.name())
        .param("id", after.id().toString())
        .param("most", most)
        .query(JdbcServiceStore::service)
        .list();
  }

  @Override
  public Optional<Service> find(UUID id) {
    return database
        .sql(SERVICE + "where id = ?")
        .param(id)
        .query(JdbcServiceStore::service)
        .optional();
  }

  @Override
  public void add(UUID tenant, Service service) {
    ServicePlan plan = service.plan();
    unlessTaken(
        () ->
            database
                .sql(
                    """
                    insert into service
                      (id, tenant_id, name, code, kind, criticality, state, customer_ref, version,
                       created_at, updated_at)
                    values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """)
                .params(
                    service.id(),
                    tenant,
                    plan.name(),
                    plan.code(),
                    plan.kind().name(),
                    plan.criticality().word(),
                    plan.state().word(),
                    plan.customerRef(),
                    service.version(),
                    Timestamp.from(service.createdAt()),
                    Timestamp.from(service.updatedAt()))
                .update());
  }

  @Override
  public void replace(Service service) {
    ServicePlan plan = service.plan();
    unlessTaken(
        () ->
            database
                .sql(
                    """
                    update service
                       set name = ?, code = ?, kind = ?, criticality = ?, state = ?,
                           customer_ref = ?, version = ?, updated_at = ?
                     where id = ?
                    """)
                .params(
                    plan.name(),
                    plan.code(),
                    plan.kind().name(),
                    plan.criticality().word(),
                    plan.state().word(),
                    plan.customerRef(),
                    service.version(),
                    Timestamp.from(service.updatedAt()),
                    service.id())
                .update());
  }

  private static void unlessTaken(Runnable write) {
    try {
      write.run();
    } catch (DuplicateKeyException taken) {
      if (!String.valueOf(taken.getMessage()).contains("service_code")) {
        throw taken;
      }
      throw Problems.refusal(HttpStatus.CONFLICT, "code-taken", "Another service has this code.");
    }
  }

  @Override
  public void remember(UUID tenant, Service service, List<Group> groups, Instant now) {
    Caller caller = Caller.current();
    database
        .sql(
            """
            with closed as (
              update service_history set valid_to = :now
               where service_id = :id and valid_to is null)
            insert into service_history
              (service_id, tenant_id, version, valid_from, snapshot, actor_id, actor_name)
            values (:id, :tenant, :version, :now, :snapshot::jsonb, :actor, :name)
            """)
        .param("now", Timestamp.from(now))
        .param("id", service.id())
        .param("tenant", tenant)
        .param("version", service.version())
        .param("snapshot", json.writeValueAsString(new Snapshot(service.plan(), groups)))
        .param("actor", caller.id())
        .param("name", caller.name())
        .update();
  }

  @Override
  public void remove(UUID id, Instant now) {
    database
        .sql(
            """
            with gone as (delete from service where id = :id returning id)
            update service_history h set valid_to = :now
              from gone where h.service_id = gone.id and h.valid_to is null
            """)
        .param("id", id)
        .param("now", Timestamp.from(now))
        .update();
  }

  @Override
  public List<Group> groups(UUID service) {
    Map<UUID, List<Member>> groups =
        database
            .sql(
                """
                select g.id as group_id, g.name as group_name, g.min_up,
                       coalesce(r.id, s.id) as id, coalesce(r.name, s.name) as name,
                       coalesce(r.kind, s.kind) as kind, s.id is not null as is_service
                  from redundancy_group g
                  join service_dependency d on d.group_id = g.id
                  left join resource r on r.id = d.provider_resource
                  left join service s on s.id = d.provider_service
                 where g.service_id = ?
                 order by g.name, 5, 4
                 limit 2000
                """)
            .param(service)
            .query(
                (row, number) ->
                    new Member(
                        row.getObject("group_id", UUID.class),
                        row.getString("group_name"),
                        row.getInt("min_up"),
                        node(row)))
            .stream()
            .collect(Collectors.groupingBy(Member::group, LinkedHashMap::new, Collectors.toList()));
    return groups.values().stream()
        .map(
            members ->
                new Group(
                    members.getFirst().group(),
                    members.getFirst().name(),
                    members.getFirst().minUp(),
                    members.stream().map(Member::provider).toList()))
        .toList();
  }

  @Override
  public void setGroups(UUID tenant, UUID service, List<Group> groups, Instant now) {
    database.sql("delete from redundancy_group where service_id = ?").param(service).update();
    if (groups.isEmpty()) {
      return;
    }
    List<UUID> ids = new ArrayList<>();
    List<UUID> owners = new ArrayList<>();
    List<@Nullable UUID> resources = new ArrayList<>();
    List<@Nullable UUID> services = new ArrayList<>();
    for (Group group : groups) {
      for (Node provider : group.providers()) {
        boolean isResource = provider.type() == Type.RESOURCE;
        ids.add(Uuid7.at(now));
        owners.add(group.id());
        resources.add(isResource ? provider.id() : null);
        services.add(isResource ? null : provider.id());
      }
    }
    database
        .sql(
            """
            with made as (
              insert into redundancy_group (id, tenant_id, service_id, name, min_up)
              select n.id, :tenant, :service, n.name, n.min_up
                from unnest(:groups::uuid[], :names::text[], :least::int[]) as n (id, name, min_up))
            insert into service_dependency
              (id, tenant_id, group_id, provider_resource, provider_service)
            select n.id, :tenant, n.owner, n.resource, n.service
              from unnest(:ids::uuid[], :owners::uuid[], :resources::uuid[], :services::uuid[])
                   as n (id, owner, resource, service)
            """)
        .param("tenant", tenant)
        .param("service", service)
        .param("groups", groups.stream().map(Group::id).toArray(UUID[]::new))
        .param("names", groups.stream().map(Group::name).toArray(String[]::new))
        .param("least", groups.stream().map(Group::minUp).toArray(Integer[]::new))
        .param("ids", ids.toArray(UUID[]::new))
        .param("owners", owners.toArray(UUID[]::new))
        .param("resources", resources.toArray(UUID[]::new))
        .param("services", services.toArray(UUID[]::new))
        .update();
  }

  @Override
  public Map<Ref, Node> nodes(Collection<Ref> wanted) {
    return database
        .sql(
            """
            select id, name, kind, false as is_service
              from resource
             where id = any(:resources) and lifecycle <> 'removed'
               and kind not in ('REGION', 'SITE')
            union all
            select id, name, kind, true from service where id = any(:services)
            """)
        .param("resources", ids(wanted, Type.RESOURCE))
        .param("services", ids(wanted, Type.SERVICE))
        .query((row, number) -> node(row))
        .stream()
        .collect(Collectors.toMap(Node::ref, Function.identity()));
  }

  @Override
  public boolean needs(Collection<UUID> services, UUID other) {
    return database
        .sql(
            """
            with recursive needed (id) as (
              select unnest(:services::uuid[])
              union
              select d.provider_service
                from needed n
                join redundancy_group g on g.service_id = n.id
                join service_dependency d on d.group_id = g.id
               where d.provider_service is not null)
            select exists (select 1 from needed where id = :other) limit 1
            """)
        .param("services", services.toArray(UUID[]::new))
        .param("other", other)
        .query(Boolean.class)
        .single();
  }

  @Override
  public List<Node> usersOf(UUID service, int most) {
    return database
        .sql(
            """
            select distinct s.id, s.name, s.kind, true as is_service
              from service_dependency d
              join redundancy_group g on g.id = d.group_id
              join service s on s.id = g.service_id
             where d.provider_service = ?
             order by s.name, s.id
             limit ?
            """)
        .params(service, most)
        .query((row, number) -> node(row))
        .list();
  }

  private static UUID[] ids(Collection<Ref> wanted, Type type) {
    Stream<Ref> refs = wanted.stream().filter(ref -> ref.type() == type);
    return refs.map(Ref::id).toArray(UUID[]::new);
  }

  static Node node(ResultSet row) throws SQLException {
    return new Node(
        row.getBoolean("is_service") ? Type.SERVICE : Type.RESOURCE,
        row.getObject("id", UUID.class),
        row.getString("name"),
        row.getString("kind"));
  }

  private static Service service(ResultSet row, int number) throws SQLException {
    return new Service(
        row.getObject("id", UUID.class),
        new ServicePlan(
            row.getString("name"),
            row.getString("code"),
            ServiceKind.valueOf(row.getString("kind")),
            Criticality.of(row.getString("criticality")).orElseThrow(),
            ServiceState.of(row.getString("state")).orElseThrow(),
            row.getString("customer_ref")),
        row.getInt("version"),
        row.getObject("created_at", OffsetDateTime.class).toInstant(),
        row.getObject("updated_at", OffsetDateTime.class).toInstant());
  }
}
