package dev.faultline.intake.adapter.out.jdbc;

import dev.faultline.intake.application.Position;
import dev.faultline.intake.application.SourceStore;
import dev.faultline.intake.domain.Binding;
import dev.faultline.intake.domain.Binding.Scheme;
import dev.faultline.intake.domain.EngineId;
import dev.faultline.intake.domain.EngineOwner;
import dev.faultline.intake.domain.EventSource;
import dev.faultline.intake.domain.SourceChannel;
import dev.faultline.intake.domain.SourcePlan;
import dev.faultline.intake.domain.Trust;
import dev.faultline.platform.Uuid7;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.IntFunction;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
@Transactional
class JdbcSourceStore implements SourceStore {

  private static final String SOURCE =
      """
      select s.id, s.name, s.channel, s.profile_id, s.poll_profile_id, s.element_id, s.trust,
             s.enabled, s.expected_interval_s, s.version, s.created_at, s.updated_at, o.engine_id,
             b.schemes, b.bound
        from event_source s
        left join engine_owner o on o.tenant_id = s.tenant_id and o.source_id = s.id
        cross join lateral (
          select array_agg(scheme order by scheme, value) as schemes,
                 array_agg(value order by scheme, value) as bound
            from source_binding
           where tenant_id = s.tenant_id and source_id = s.id and generation = 'CURRENT') b
      """;

  private final JdbcClient database;

  JdbcSourceStore(JdbcClient database) {
    this.database = database;
  }

  @Override
  public List<EventSource> page(Position after, int most) {
    return database
        .sql(SOURCE + "where (s.name, s.id) > (?, ?) order by s.name, s.id limit ?")
        .params(after.name(), after.id(), most)
        .query(JdbcSourceStore::source)
        .list();
  }

  @Override
  public Optional<EventSource> find(UUID id) {
    return database
        .sql(SOURCE + "where s.id = ?")
        .param(id)
        .query(JdbcSourceStore::source)
        .optional();
  }

  @Override
  public Optional<EventSource> lock(UUID id) {
    database
        .sql("select id from event_source where id = ? for update")
        .param(id)
        .query(UUID.class)
        .optional();
    return find(id);
  }

  @Override
  public void add(UUID tenant, EventSource source) {
    SourcePlan plan = source.plan();
    Rows.unlessTaken(
        () -> {
          database
              .sql(
                  """
                  insert into event_source
                    (id, tenant_id, name, channel, profile_id, poll_profile_id, element_id, trust,
                     enabled, expected_interval_s, version, created_at, updated_at)
                  values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                  """)
              .params(
                  source.id(),
                  tenant,
                  plan.name(),
                  plan.channel().name(),
                  plan.profileId(),
                  plan.pollProfileId(),
                  plan.elementId(),
                  source.trust().name(),
                  plan.enabled(),
                  plan.expectedIntervalSeconds(),
                  source.version(),
                  Timestamp.from(source.createdAt()),
                  Timestamp.from(source.updatedAt()))
              .update();
          own(tenant, source);
          bind(tenant, source, source.bindings());
        });
  }

  @Override
  public void replace(
      UUID tenant,
      EventSource before,
      EventSource after,
      Collection<Binding> gone,
      Collection<Binding> made) {
    SourcePlan plan = after.plan();
    boolean isOtherEngine = !Objects.equals(before.plan().engineId(), plan.engineId());
    Rows.unlessTaken(
        () -> {
          database
              .sql(
                  """
                  update event_source
                     set name = ?, channel = ?, profile_id = ?, poll_profile_id = ?, element_id = ?,
                         trust = ?, enabled = ?, expected_interval_s = ?, version = ?, updated_at = ?
                   where id = ?
                  """)
              .params(
                  plan.name(),
                  plan.channel().name(),
                  plan.profileId(),
                  plan.pollProfileId(),
                  plan.elementId(),
                  after.trust().name(),
                  plan.enabled(),
                  plan.expectedIntervalSeconds(),
                  after.version(),
                  Timestamp.from(after.updatedAt()),
                  after.id())
              .update();
          unbind(after.id(), gone);
          if (isOtherEngine) {
            database.sql("delete from engine_owner where source_id = ?").param(after.id()).update();
            own(tenant, after);
          }
          bind(tenant, after, made);
        });
  }

  private void own(UUID tenant, EventSource source) {
    EngineId engine = source.plan().engineId();
    if (engine != null) {
      database
          .sql(
              """
              insert into engine_owner (engine_id, tenant_id, source_id, created_at)
              values (?, ?, ?, ?)
              """)
          .params(engine.bytes(), tenant, source.id(), Timestamp.from(source.updatedAt()))
          .update();
    }
  }

  private void bind(UUID tenant, EventSource source, Collection<Binding> made) {
    if (made.isEmpty()) {
      return;
    }
    Instant now = source.updatedAt();
    database
        .sql(
            """
            insert into source_binding (id, tenant_id, source_id, generation, scheme, value)
            select id, ?, ?, 'CURRENT', scheme, value
              from unnest(?::uuid[], ?::text[], ?::text[]) as made (id, scheme, value)
            """)
        .params(
            tenant,
            source.id(),
            made.stream().map(binding -> Uuid7.at(now)).toArray(UUID[]::new),
            schemes(made),
            values(made))
        .update();
  }

  private void unbind(UUID source, Collection<Binding> gone) {
    if (gone.isEmpty()) {
      return;
    }
    database
        .sql(
            """
            delete from source_binding
             where source_id = ?
               and (scheme, value) in (select * from unnest(?::text[], ?::text[]))
            """)
        .params(source, schemes(gone), values(gone))
        .update();
  }

  private static String[] schemes(Collection<Binding> bindings) {
    return bindings.stream().map(binding -> binding.scheme().name()).toArray(String[]::new);
  }

  private static String[] values(Collection<Binding> bindings) {
    return bindings.stream().map(Binding::value).toArray(String[]::new);
  }

  @Override
  public void remove(UUID id) {
    database.sql("delete from event_source where id = ?").param(id).update();
  }

  @Override
  public List<EngineOwner> unused(Instant ownedBefore, int most) {
    return database
        .sql(
            """
            select engine_id, tenant_id, source_id, created_at from engine_owner
             where first_authenticated_at is null and created_at < ? order by created_at limit ?
            """)
        .params(Timestamp.from(ownedBefore), most)
        .query(
            (row, number) ->
                new EngineOwner(
                    EngineId.of(row.getBytes("engine_id")),
                    row.getObject("tenant_id", UUID.class),
                    row.getObject("source_id", UUID.class),
                    Rows.moment(row, "created_at"),
                    null))
        .list();
  }

  @Override
  public boolean hasElement(UUID id) {
    return database
        .sql(
            """
            select exists (select from element_endpoint
                            where element_id = ? and lifecycle <> 'removed')
            """)
        .param(id)
        .query(Boolean.class)
        .single();
  }

  @Override
  public void learn(UUID tenant, Collection<Element> elements) {
    database
        .sql(
            """
            insert into element_endpoint as known
              (element_id, tenant_id, name, address, port, lifecycle, version)
            select distinct on (id) id, ?, name, address::inet, port, lifecycle, version
              from unnest(?::uuid[], ?::text[], ?::text[], ?::int[], ?::text[], ?::int[])
                   as told (id, name, address, port, lifecycle, version)
             order by id, version desc
            on conflict (element_id) do update
               set name = excluded.name, address = excluded.address, port = excluded.port,
                   lifecycle = excluded.lifecycle, version = excluded.version
             where known.version < excluded.version
            """)
        .params(
            tenant,
            column(elements, UUID[]::new, Element::id),
            column(elements, String[]::new, Element::name),
            column(elements, String[]::new, Element::address),
            column(elements, Integer[]::new, Element::port),
            column(elements, String[]::new, Element::lifecycle),
            column(elements, Integer[]::new, Element::version))
        .update();
  }

  private static <T> T[] column(
      Collection<Element> elements, IntFunction<T[]> array, Function<Element, @Nullable T> value) {
    return elements.stream().map(value).toArray(array);
  }

  private static EventSource source(ResultSet row, int number) throws SQLException {
    byte[] engine = row.getBytes("engine_id");
    List<Binding> bindings = bindings(row);
    return new EventSource(
        row.getObject("id", UUID.class),
        new SourcePlan(
            row.getString("name"),
            SourceChannel.valueOf(row.getString("channel")),
            row.getObject("profile_id", UUID.class),
            row.getObject("poll_profile_id", UUID.class),
            row.getObject("element_id", UUID.class),
            engine == null ? null : EngineId.of(engine),
            bindings.stream()
                .filter(binding -> binding.scheme() == Scheme.V2C)
                .map(Binding::address)
                .findFirst()
                .orElse(null),
            null,
            row.getBoolean("enabled"),
            row.getObject("expected_interval_s", Integer.class)),
        Trust.valueOf(row.getString("trust")),
        bindings,
        row.getInt("version"),
        Rows.moment(row, "created_at"),
        Rows.moment(row, "updated_at"));
  }

  private static List<Binding> bindings(ResultSet row) throws SQLException {
    if (row.getArray("schemes") == null) {
      return List.of();
    }
    String[] schemes = (String[]) row.getArray("schemes").getArray();
    String[] values = (String[]) row.getArray("bound").getArray();
    List<Binding> bindings = new ArrayList<>(schemes.length);
    for (int number = 0; number < schemes.length; number++) {
      bindings.add(new Binding(Scheme.valueOf(schemes[number]), values[number]));
    }
    return bindings;
  }
}
