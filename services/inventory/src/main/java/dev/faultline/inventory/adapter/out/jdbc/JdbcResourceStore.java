package dev.faultline.inventory.adapter.out.jdbc;

import dev.faultline.inventory.application.ResourceStore;
import dev.faultline.inventory.domain.Endpoint;
import dev.faultline.inventory.domain.ImportBatch.Held;
import dev.faultline.inventory.domain.Kind;
import dev.faultline.inventory.domain.Lifecycle;
import dev.faultline.inventory.domain.Place;
import dev.faultline.inventory.domain.Plan;
import dev.faultline.inventory.domain.Relation;
import dev.faultline.inventory.domain.RelationType;
import dev.faultline.inventory.domain.Resource;
import dev.faultline.inventory.domain.Role;
import dev.faultline.platform.audit.Caller;
import dev.faultline.platform.web.Problems;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

@Repository
@Transactional
class JdbcResourceStore implements ResourceStore {

  private static final TypeReference<Map<String, Object>> VALUES = new TypeReference<>() {};
  private static final TypeReference<List<ExternalRef>> REFS = new TypeReference<>() {};

  private static final String LISTED =
      """
       r.id, r.kind, r.role, r.name, r.dn, r.parent_id, r.site_id, r.element_id, r.lifecycle,
       r.vendor, r.model, r.serial, host(r.mgmt_address) as mgmt_address, r.mgmt_port,
       r.planned, r.observed, r.observed_at, r.version, r.created_at, r.updated_at, r.removed_at
      """;
  private static final String RETURNING =
      "returning"
          + LISTED
          + """
            , (select coalesce(jsonb_agg(jsonb_build_object('scheme', e.scheme, 'value', e.value)
                                order by e.scheme, e.value), '[]')
                 from resource_external_ref e
                where e.resource_id = r.id and e.valid_to is null) as external_refs
          """;
  private static final String ADD =
      """
      insert into resource as r
        (id, tenant_id, kind, role, name, dn, parent_id, site_id, element_id, lifecycle, vendor,
         model, serial, mgmt_address, mgmt_port, planned, version, created_at, updated_at)
      select id, ?::uuid, kind, role, name, dn, parent_id, site_id, element_id, lifecycle, vendor,
             model, serial, mgmt_address, mgmt_port, planned, version, created_at, updated_at
        from jsonb_populate_recordset(null::resource, ?::jsonb)
      """;
  private static final String OR_REPLACE =
      """
      on conflict (id) do update
         set name = excluded.name, lifecycle = excluded.lifecycle, vendor = excluded.vendor,
             model = excluded.model, serial = excluded.serial, mgmt_address = excluded.mgmt_address,
             mgmt_port = excluded.mgmt_port, planned = excluded.planned, version = excluded.version,
             updated_at = excluded.updated_at
      """;
  private static final String STANDING =
      "select "
          + LISTED
          + """
            , (select coalesce(jsonb_agg(jsonb_build_object('id', p.id, 'type', p.type, 'to', p.to_id,
                                 'version', p.version, 'attrs', p.attrs)), '[]')
                 from resource_relation p
                where p.from_id = r.id and p.type in ('POWERED_BY', 'DEPENDS_ON')) as relations
            from resource r
           where r.lifecycle <> 'removed'
             and r.id in (
               select d.id from resource d where d.dn = any(?) and d.lifecycle <> 'removed'
               union
               select s.id from resource s where s.serial = any(?) and s.lifecycle <> 'removed'
               union
               select m.id
                 from resource m
                 join unnest(?::inet[], ?::int[]) as e (address, port)
                   on m.mgmt_address = e.address and m.mgmt_port = e.port
                where m.lifecycle <> 'removed')
          """;
  private static final String REPLACE =
      """
      update resource r
         set name = n.name, dn = n.dn, parent_id = n.parent_id, site_id = n.site_id,
             element_id = n.element_id, lifecycle = n.lifecycle, vendor = n.vendor,
             model = n.model, serial = n.serial, mgmt_address = n.mgmt_address,
             mgmt_port = n.mgmt_port, planned = n.planned, version = n.version,
             updated_at = n.updated_at, removed_at = n.removed_at
        from jsonb_populate_recordset(null::resource, ?::jsonb) n
       where r.id = n.id
      """;
  private static final String MOVE =
      """
      update resource r
         set dn = :after || substr(r.dn, length(:before) + 1),
             site_id = coalesce(:site::uuid, r.site_id),
             element_id = coalesce(:element::uuid, r.element_id),
             version = r.version + 1, updated_at = :now
       where r.dn >= :before || '/' and r.dn < :before || '0' and r.lifecycle <> 'removed'
      """;
  private static final String FIND = "select " + LISTED + " from resource r ";
  private static final String AT =
      "select "
          + LISTED
          + """
             from resource_history h
            cross join lateral jsonb_populate_record(null::resource, h.snapshot) r
            where h.resource_id = :id and h.valid_from <= :moment
              and (h.valid_to is null or h.valid_to > :moment)
            order by h.version desc
            limit 1
          """;
  private static final String PAST =
      "select h.valid_from, h.valid_to, h.actor_id, h.actor_name, "
          + LISTED
          + """
             from resource_history h
            cross join lateral jsonb_populate_record(null::resource, h.snapshot) r
            where h.resource_id = ? and h.version < ?
            order by h.version desc
          """;
  private static final String PAGE =
      "select "
          + LISTED
          + """
             from resource r
            where (:kind::text is null or r.kind = :kind)
              and (:role::text is null or r.role = :role)
              and (:site::uuid is null or r.site_id = :site::uuid)
              and (:parent::uuid is null or r.parent_id = :parent::uuid)
              and case when :lifecycle::text is null then r.lifecycle <> 'removed'
                       else r.lifecycle = :lifecycle end
              and (:first::text = '' or r.name >= :first and r.name < :last)
              and (r.name, r.id) > (:name, :id::uuid)
            order by r.name, r.id
          """;
  private static final String BEHIND_EVERY_LETTER = "\uDBFF\uDFFF";
  private static final Map<String, String> TAKEN =
      Map.of(
          "\"resource_dn\"", "name-taken",
          "\"resource_serial\"", "serial-taken",
          "\"resource_management\"", "address-taken");
  private static final Map<String, String> REASONS =
      Map.of(
          "name-taken", "Another resource at this place has this name.",
          "serial-taken", "Another resource has this serial number.",
          "address-taken", "Another element has this management address and port.");

  private final JdbcClient database;
  private final JsonMapper json;

  JdbcResourceStore(JdbcClient database, JsonMapper json) {
    this.database = database;
    this.json = json;
  }

  @Override
  public void lockTree(UUID tenant) {
    database
        .sql(
            """
            insert into topology_version (tenant_id, version) values (?, 1)
            on conflict (tenant_id) do update set version = topology_version.version + 1
            """)
        .param(tenant)
        .update();
  }

  @Override
  public Map<UUID, Resource> find(Collection<UUID> ids) {
    return database
        .sql(FIND + "where r.id = any(?)")
        .param(ids.toArray(UUID[]::new))
        .query(this::resource)
        .stream()
        .collect(Collectors.toMap(Resource::id, Function.identity()));
  }

  @Override
  public Optional<Resource> findAt(UUID id, Instant moment) {
    return database
        .sql(AT)
        .param("id", id)
        .param("moment", Timestamp.from(moment))
        .query(this::resource)
        .optional();
  }

  @Override
  public List<Resource> page(Filter filter, Position after, int most) {
    return database
        .sql(PAGE + "limit :most")
        .param("kind", nameOf(filter.kind()))
        .param("role", nameOf(filter.role()))
        .param("site", textOf(filter.site()))
        .param("parent", textOf(filter.parent()))
        .param("lifecycle", filter.lifecycle() == null ? null : filter.lifecycle().word())
        .param("first", filter.namePrefix())
        .param("last", filter.namePrefix() + BEHIND_EVERY_LETTER)
        .param("name", after.name())
        .param("id", after.id().toString())
        .param("most", most)
        .query(this::resource)
        .list();
  }

  @Override
  public List<Past> history(UUID id, int beforeVersion, int most) {
    return database
        .sql(PAST + "limit ?")
        .params(id, beforeVersion, most)
        .query(
            (row, number) ->
                new Past(
                    resource(row, number),
                    row.getObject("valid_from", OffsetDateTime.class).toInstant(),
                    time(row, "valid_to"),
                    row.getString("actor_id"),
                    row.getString("actor_name")))
        .list();
  }

  @Override
  public List<User> usersOf(UUID id, boolean countsCables, int most) {
    return database
        .sql(
            """
            select r.id, r.kind, r.name, r.dn
              from (select c.id from resource c where c.parent_id = :id and c.lifecycle <> 'removed'
                    union
                    select t.from_id from resource_relation t where t.to_id = :id
                    union
                    select f.to_id from resource_relation f
                     where f.from_id = :id and f.type = 'CONNECTS' and :cables) used
              join resource r on r.id = used.id
            union
            select s.id, 'SERVICE', s.name, s.code
              from service_dependency d
              join redundancy_group g on g.id = d.group_id
              join service s on s.id = g.service_id
             where d.provider_resource = :id
             order by 4, 1
             limit :most
            """)
        .param("id", id)
        .param("cables", countsCables)
        .param("most", most)
        .query(
            (row, number) ->
                new User(
                    row.getObject("id", UUID.class),
                    row.getString("kind"),
                    row.getString("name"),
                    row.getString("dn")))
        .list();
  }

  static Named named(ResultSet row, int number) throws SQLException {
    return new Named(
        row.getObject("id", UUID.class),
        Kind.valueOf(row.getString("kind")),
        row.getString("name"),
        row.getString("dn"));
  }

  @Override
  public List<Known> add(UUID tenant, List<Resource> resources) {
    return unlessTaken(
        () ->
            database
                .sql(ADD + RETURNING)
                .params(tenant, rows(resources))
                .query(this::known)
                .stream()
                .toList());
  }

  @Override
  public List<Known> put(UUID tenant, List<Resource> resources) {
    return database
        .sql(ADD + OR_REPLACE + RETURNING)
        .params(tenant, rows(resources))
        .query(this::known)
        .stream()
        .toList();
  }

  @Override
  public List<Held> standing(
      Collection<String> dns, Collection<String> serials, Collection<Endpoint> endpoints) {
    return database
        .sql(STANDING + "limit 100000")
        .params(
            dns.toArray(String[]::new),
            serials.toArray(String[]::new),
            endpoints.stream().map(Endpoint::address).toArray(String[]::new),
            endpoints.stream().map(Endpoint::port).toArray(Integer[]::new))
        .query(this::held)
        .list();
  }

  private Held held(ResultSet row, int number) throws SQLException {
    Resource resource = resource(row, number);
    List<Relation> relations =
        json.readTree(row.getString("relations"))
            .valueStream()
            .map(
                one ->
                    new Relation(
                        UUID.fromString(one.get("id").asString()),
                        RelationType.valueOf(one.get("type").asString()),
                        resource.id(),
                        UUID.fromString(one.get("to").asString()),
                        json.convertValue(one.get("attrs"), VALUES),
                        one.get("version").asInt()))
            .toList();
    return new Held(resource, relations);
  }

  @Override
  public List<Known> replace(List<Resource> resources) {
    return unlessTaken(
        () ->
            database.sql(REPLACE + RETURNING).param(rows(resources)).query(this::known).stream()
                .toList());
  }

  @Override
  public List<Known> moveAllBelow(
      Place before, Place after, @Nullable UUID site, @Nullable UUID element, Instant now) {
    return unlessTaken(
        () ->
            database
                .sql(MOVE + RETURNING)
                .param("before", before.dn())
                .param("after", after.dn())
                .param("site", textOf(site))
                .param("element", textOf(element))
                .param("now", Timestamp.from(now))
                .query(this::known)
                .stream()
                .toList());
  }

  @Override
  public void remember(List<UUID> ids, Instant now) {
    Caller caller = Caller.current();
    database
        .sql(
            """
            with closed as (
              update resource_history set valid_to = :now
               where resource_id = any(:ids) and valid_to is null)
            insert into resource_history
              (resource_id, tenant_id, version, valid_from, snapshot, actor_id, actor_name)
            select r.id, r.tenant_id, r.version, :now, to_jsonb(r), :actor, :name
              from resource r where r.id = any(:ids)
            """)
        .param("now", Timestamp.from(now))
        .param("ids", ids.toArray(UUID[]::new))
        .param("actor", caller.id())
        .param("name", caller.name())
        .update();
  }

  @Override
  public List<UUID> bury(Instant removedBefore, Instant now, int most) {
    return database
        .sql(
            """
            update resource set tombstoned_at = ?
             where id in (
               select id from resource
                where removed_at <= ? and tombstoned_at is null
                order by removed_at limit ?
                  for update skip locked)
            returning id
            """)
        .params(Timestamp.from(now), Timestamp.from(removedBefore), most)
        .query(UUID.class)
        .list();
  }

  @Override
  public Map<Kind, Long> count() {
    return database
        .sql(
            "select kind, count(*) from resource where lifecycle <> 'removed' group by kind limit 100")
        .query((row, number) -> Map.entry(Kind.valueOf(row.getString(1)), row.getLong(2)))
        .stream()
        .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
  }

  private static List<Known> unlessTaken(Supplier<List<Known>> write) {
    try {
      return write.get();
    } catch (DataIntegrityViolationException refused) {
      String message = refused.getMostSpecificCause().getMessage();
      if (message.contains("resource_dn_length")) {
        throw Problems.refusal(
            HttpStatus.UNPROCESSABLE_CONTENT,
            "name-too-long",
            "The whole name of a resource below this one becomes too long.");
      }
      throw TAKEN.entrySet().stream()
          .filter(index -> message.contains(index.getKey()))
          .findFirst()
          .<RuntimeException>map(
              index ->
                  Problems.refusal(
                      HttpStatus.CONFLICT, index.getValue(), REASONS.get(index.getValue())))
          .orElse(refused);
    }
  }

  private String rows(List<Resource> resources) {
    return json.writeValueAsString(resources.stream().map(JdbcResourceStore::row).toList());
  }

  private static Map<String, @Nullable Object> row(Resource resource) {
    Plan plan = resource.plan();
    Place place = resource.place();
    Endpoint management = plan.management();
    Map<String, @Nullable Object> row = new HashMap<>();
    row.put("id", resource.id());
    row.put("kind", plan.kind());
    row.put("role", plan.role());
    row.put("name", plan.name());
    row.put("dn", place.dn());
    row.put("parent_id", place.parentId());
    row.put("site_id", place.siteId());
    row.put("element_id", place.elementId());
    row.put("lifecycle", plan.lifecycle().word());
    row.put("vendor", plan.vendor());
    row.put("model", plan.model());
    row.put("serial", plan.serial());
    row.put("mgmt_address", management == null ? null : management.address());
    row.put("mgmt_port", management == null ? null : management.port());
    row.put("planned", plan.planned());
    row.put("version", resource.version());
    row.put("created_at", resource.createdAt().toString());
    row.put("updated_at", resource.updatedAt().toString());
    row.put("removed_at", textOf(resource.removedAt()));
    return row;
  }

  private Known known(ResultSet row, int number) throws SQLException {
    return new Known(resource(row, number), json.readValue(row.getString("external_refs"), REFS));
  }

  private Resource resource(ResultSet row, int number) throws SQLException {
    String role = row.getString("role");
    String address = row.getString("mgmt_address");
    String observed = row.getString("observed");
    return new Resource(
        row.getObject("id", UUID.class),
        new Plan(
            Kind.valueOf(row.getString("kind")),
            role == null ? null : Role.valueOf(role),
            row.getString("name"),
            Lifecycle.of(row.getString("lifecycle")).orElseThrow(),
            row.getString("vendor"),
            row.getString("model"),
            row.getString("serial"),
            address == null ? null : Endpoint.of(address, row.getInt("mgmt_port")),
            json.readValue(row.getString("planned"), VALUES)),
        new Place(
            row.getString("dn"),
            row.getObject("parent_id", UUID.class),
            row.getObject("site_id", UUID.class),
            row.getObject("element_id", UUID.class)),
        observed == null ? null : json.readValue(observed, VALUES),
        time(row, "observed_at"),
        row.getInt("version"),
        row.getObject("created_at", OffsetDateTime.class).toInstant(),
        row.getObject("updated_at", OffsetDateTime.class).toInstant(),
        time(row, "removed_at"));
  }

  static @Nullable Instant time(ResultSet row, String column) throws SQLException {
    OffsetDateTime time = row.getObject(column, OffsetDateTime.class);
    return time == null ? null : time.toInstant();
  }

  private static @Nullable String nameOf(@Nullable Enum<?> value) {
    return value == null ? null : value.name();
  }

  private static @Nullable String textOf(@Nullable Object value) {
    return value == null ? null : value.toString();
  }
}
