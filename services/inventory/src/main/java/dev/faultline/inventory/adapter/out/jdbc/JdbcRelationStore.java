package dev.faultline.inventory.adapter.out.jdbc;

import dev.faultline.inventory.application.RelationStore;
import dev.faultline.inventory.domain.Relation;
import dev.faultline.inventory.domain.RelationType;
import dev.faultline.platform.audit.Caller;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

@Repository
@Transactional
class JdbcRelationStore implements RelationStore {

  private static final TypeReference<Map<String, Object>> VALUES = new TypeReference<>() {};

  private final JdbcClient database;
  private final JsonMapper json;

  JdbcRelationStore(JdbcClient database, JsonMapper json) {
    this.database = database;
    this.json = json;
  }

  @Override
  public int countFrom(RelationType type, UUID from) {
    return database
        .sql("select count(*) from resource_relation where type = ? and from_id = ?")
        .params(type.name(), from)
        .query(Integer.class)
        .single();
  }

  @Override
  public boolean add(UUID tenant, Relation relation, Instant now) {
    Caller caller = Caller.current();
    return database
            .sql(
                """
                with made as (
                  insert into resource_relation
                    (id, tenant_id, type, from_id, to_id, attrs, version, created_at)
                  values (:id, :tenant, :type, :from, :to, :attrs::jsonb, :version, :now)
                  on conflict (tenant_id, type, from_id, to_id) do nothing
                  returning *)
                insert into relation_history
                  (relation_id, tenant_id, version, valid_from, type, from_id, to_id, attrs,
                   actor_id, actor_name)
                select id, tenant_id, version, created_at, type, from_id, to_id, attrs, :actor, :name
                  from made
                """)
            .param("id", relation.id())
            .param("tenant", tenant)
            .param("type", relation.type().name())
            .param("from", relation.fromId())
            .param("to", relation.toId())
            .param("attrs", json.writeValueAsString(relation.attrs()))
            .param("version", relation.version())
            .param("now", Timestamp.from(now))
            .param("actor", caller.id())
            .param("name", caller.name())
            .update()
        == 1;
  }

  @Override
  public Optional<Relation> find(UUID id) {
    return database
        .sql(
            """
            select id, type, from_id, to_id, attrs, version from resource_relation where id = ?
            """)
        .param(id)
        .query(this::relation)
        .optional();
  }

  @Override
  public List<Seen> of(UUID resource, Instant moment, UUID after, int most) {
    return database
        .sql(
            """
            select h.relation_id, h.type, h.from_id, h.to_id, h.attrs, h.version,
                   o.resource_id as id, o.snapshot->>'kind' as kind, o.snapshot->>'name' as name,
                   o.snapshot->>'dn' as dn
              from relation_history h
              join resource_history o
                on o.resource_id = case when h.from_id = :resource then h.to_id else h.from_id end
               and o.valid_from <= :moment and (o.valid_to is null or o.valid_to > :moment)
             where (h.from_id = :resource or h.to_id = :resource)
               and h.relation_id > :after
               and h.valid_from <= :moment and (h.valid_to is null or h.valid_to > :moment)
             order by h.relation_id
             limit :most
            """)
        .param("resource", resource)
        .param("after", after)
        .param("moment", Timestamp.from(moment))
        .param("most", most)
        .query(
            (row, number) ->
                new Seen(
                    relation(row, row.getObject("relation_id", UUID.class)),
                    JdbcResourceStore.named(row, number)))
        .list();
  }

  @Override
  public List<Seen> needsOf(UUID dependent) {
    return database
        .sql(
            """
            select r.id as relation_id, r.type, r.from_id, r.to_id, r.attrs, r.version,
                   o.id, o.kind, o.name, o.dn
              from resource_relation r
              join resource o on o.id = r.to_id
             where r.from_id = ? and r.type = 'DEPENDS_ON'
             order by r.attrs ->> 'group', o.dn
             limit 2000
            """)
        .param(dependent)
        .query(
            (row, number) ->
                new Seen(
                    relation(row, row.getObject("relation_id", UUID.class)),
                    JdbcResourceStore.named(row, number)))
        .list();
  }

  @Override
  public void remove(UUID id, Instant now) {
    database
        .sql(
            """
            with gone as (delete from resource_relation where id = :id returning id)
            update relation_history h set valid_to = :now
              from gone where h.relation_id = gone.id and h.valid_to is null
            """)
        .param("id", id)
        .param("now", Timestamp.from(now))
        .update();
  }

  @Override
  public void exchange(UUID tenant, List<Relation> gone, List<Relation> made, Instant now) {
    Caller caller = Caller.current();
    database
        .sql(
            """
            with gone as (delete from resource_relation where id = any(:gone) returning id),
            closed as (
              update relation_history h set valid_to = :now
                from gone where h.relation_id = gone.id and h.valid_to is null),
            made as (
              insert into resource_relation
                (id, tenant_id, type, from_id, to_id, attrs, version, created_at)
              select n.id, :tenant, n.type, n.from_id, n.to_id, n.attrs::jsonb, 1, :now
                from unnest(:ids::uuid[], :types::text[], :from::uuid[], :to::uuid[],
                            :attrs::text[]) as n (id, type, from_id, to_id, attrs)
              returning *)
            insert into relation_history
              (relation_id, tenant_id, version, valid_from, type, from_id, to_id, attrs,
               actor_id, actor_name)
            select id, tenant_id, version, created_at, type, from_id, to_id, attrs, :actor, :name
              from made
            """)
        .param("tenant", tenant)
        .param("now", Timestamp.from(now))
        .param("gone", all(gone, Relation::id))
        .param("ids", all(made, Relation::id))
        .param("types", made.stream().map(one -> one.type().name()).toArray(String[]::new))
        .param("from", all(made, Relation::fromId))
        .param("to", all(made, Relation::toId))
        .param(
            "attrs",
            made.stream().map(one -> json.writeValueAsString(one.attrs())).toArray(String[]::new))
        .param("actor", caller.id())
        .param("name", caller.name())
        .update();
  }

  private static UUID[] all(List<Relation> relations, Function<Relation, UUID> part) {
    return relations.stream().map(part).toArray(UUID[]::new);
  }

  @Override
  public List<Relation> removeFrom(UUID resource, Instant now) {
    return database
        .sql(
            """
            with gone as (
              delete from resource_relation where from_id = :resource
              returning id, type, from_id, to_id, attrs, version),
            closed as (
              update relation_history h set valid_to = :now
                from gone where h.relation_id = gone.id and h.valid_to is null)
            select id, type, from_id, to_id, attrs, version from gone order by id
            """)
        .param("resource", resource)
        .param("now", Timestamp.from(now))
        .query(this::relation)
        .stream()
        .toList();
  }

  private Relation relation(ResultSet row, int number) throws SQLException {
    return relation(row, row.getObject("id", UUID.class));
  }

  private Relation relation(ResultSet row, UUID id) throws SQLException {
    return new Relation(
        id,
        RelationType.valueOf(row.getString("type")),
        row.getObject("from_id", UUID.class),
        row.getObject("to_id", UUID.class),
        json.readValue(row.getString("attrs"), VALUES),
        row.getInt("version"));
  }
}
