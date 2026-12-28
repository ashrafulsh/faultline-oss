package dev.faultline.intake.adapter.out.jdbc;

import dev.faultline.intake.application.Position;
import dev.faultline.intake.application.SourceStore;
import dev.faultline.intake.domain.Binding;
import dev.faultline.intake.domain.Binding.Generation;
import dev.faultline.intake.domain.Binding.Scheme;
import dev.faultline.intake.domain.EngineId;
import dev.faultline.intake.domain.EngineOwner;
import dev.faultline.intake.domain.EventSource;
import dev.faultline.intake.domain.SourceChannel;
import dev.faultline.intake.domain.SourcePlan;
import dev.faultline.intake.domain.SyslogOrigin;
import dev.faultline.intake.domain.TlsOrigin;
import dev.faultline.intake.domain.Trust;
import dev.faultline.platform.Uuid7;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;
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
             s.enabled, s.expected_interval_s, s.syslog_zone, s.authority_id, s.version, s.created_at,
             s.updated_at, o.engine_id,
             b.generations, b.schemes, b.bound, b.secrets, b.seen
        from event_source s
        left join engine_owner o on o.tenant_id = s.tenant_id and o.source_id = s.id
        cross join lateral (
          select array_agg(generation order by generation, scheme, value) as generations,
                 array_agg(scheme order by generation, scheme, value) as schemes,
                 array_agg(value order by generation, scheme, value) as bound,
                 array_agg(encode(secret_hash, 'hex') order by generation, scheme, value) as secrets,
                 array_agg(seen_at order by generation, scheme, value) as seen
            from source_binding
           where tenant_id = s.tenant_id and source_id = s.id) b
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
  public List<EventSource> lockAllOf(UUID profile, int most) {
    database
        .sql(
            """
            select count(*) from (
              select id from event_source where profile_id = ? order by id for update) locked
            """)
        .param(profile)
        .query(Long.class)
        .single();
    return database
        .sql(SOURCE + "where s.profile_id = ? order by s.name limit ?")
        .params(profile, most)
        .query(JdbcSourceStore::source)
        .list();
  }

  @Override
  public void bind(UUID tenant, Map<UUID, Binding> perSource, Instant now) {
    List<UUID> sources = List.copyOf(perSource.keySet());
    Rows.unlessTaken(
        () -> bind(tenant, sources, sources.stream().map(perSource::get).toList(), now));
  }

  @Override
  public void keepOnly(UUID profile, Generation kept) {
    database
        .sql(
            """
            select count(*) from (
              select b.id from source_binding b
                join event_source s on s.tenant_id = b.tenant_id and s.id = b.source_id
               where s.profile_id = ? order by b.id for update of b) locked
            """)
        .param(profile)
        .query(Long.class)
        .single();
    database
        .sql(
            """
            delete from source_binding b using event_source s
             where s.tenant_id = b.tenant_id and s.id = b.source_id and s.profile_id = ?
               and b.scheme in ('ENGINE_USER', 'INFORM_USER') and b.generation <> ?
            """)
        .params(profile, kept.name())
        .update();
    if (kept == Generation.NEXT) {
      database
          .sql(
              """
              update source_binding b set generation = 'CURRENT' from event_source s
               where s.tenant_id = b.tenant_id and s.id = b.source_id and s.profile_id = ?
                 and b.generation = 'NEXT'
              """)
          .param(profile)
          .update();
    }
  }

  @Override
  public void seen(Map<UUID, Instant> perBinding) {
    List<UUID> bindings = List.copyOf(perBinding.keySet());
    database
        .sql(
            """
            with heard as (
              select b.id, n.seen
                from unnest(?::uuid[], ?::timestamptz[]) as n (id, seen)
                join source_binding b on b.id = n.id
               order by b.id for update of b)
            update source_binding b set seen_at = heard.seen from heard where b.id = heard.id
            """)
        .params(
            bindings.toArray(UUID[]::new),
            bindings.stream().map(id -> perBinding.get(id).toString()).toArray(String[]::new))
        .update();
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
                     enabled, expected_interval_s, syslog_zone, authority_id, version, created_at,
                     updated_at)
                  values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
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
                  plan.zone(),
                  plan.tls() == null ? null : plan.tls().authorityId(),
                  source.version(),
                  Timestamp.from(source.createdAt()),
                  Timestamp.from(source.updatedAt()))
              .update();
          own(tenant, source);
          bind(tenant, source.id(), source.bindings(), source.updatedAt());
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
                         trust = ?, enabled = ?, expected_interval_s = ?, syslog_zone = ?,
                         authority_id = ?, version = ?, updated_at = ?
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
                  plan.zone(),
                  plan.tls() == null ? null : plan.tls().authorityId(),
                  after.version(),
                  Timestamp.from(after.updatedAt()),
                  after.id())
              .update();
          unbind(after.id(), gone);
          if (isOtherEngine) {
            database.sql("delete from engine_owner where source_id = ?").param(after.id()).update();
            own(tenant, after);
          }
          bind(tenant, after.id(), made, after.updatedAt());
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

  private void bind(UUID tenant, UUID source, Collection<Binding> made, Instant now) {
    bind(tenant, Collections.nCopies(made.size(), source), made, now);
  }

  private void bind(UUID tenant, List<UUID> sources, Collection<Binding> made, Instant now) {
    if (made.isEmpty()) {
      return;
    }
    database
        .sql(
            """
            insert into source_binding
              (id, tenant_id, source_id, generation, scheme, value, secret_hash)
            select id, ?, source, generation, scheme, value, decode(secret, 'hex')
              from unnest(?::uuid[], ?::uuid[], ?::text[], ?::text[], ?::text[], ?::text[])
                     as made (id, source, generation, scheme, value, secret)
            """)
        .params(
            tenant,
            made.stream().map(binding -> Uuid7.at(now)).toArray(UUID[]::new),
            sources.toArray(UUID[]::new),
            made.stream().map(binding -> binding.generation().name()).toArray(String[]::new),
            schemes(made),
            values(made),
            made.stream().map(Binding::secretHash).toArray(String[]::new))
        .update();
  }

  private void unbind(UUID source, Collection<Binding> gone) {
    if (gone.isEmpty()) {
      return;
    }
    database
        .sql(
            """
            with gone as (
              select id from source_binding
               where source_id = ?
                 and (scheme, value) in (select * from unnest(?::text[], ?::text[]))
               order by id for update)
            delete from source_binding b using gone where b.id = gone.id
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
            select * from (
              select engine_id, tenant_id, source_id, created_at from engine_owner
               where first_authenticated_at is null and created_at < ?
               order by created_at limit ?) oldest
             order by source_id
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
            syslog(bindings, row.getString("syslog_zone")),
            tls(bindings, row.getObject("authority_id", UUID.class), row.getString("syslog_zone")),
            row.getBoolean("enabled"),
            row.getObject("expected_interval_s", Integer.class)),
        Trust.valueOf(row.getString("trust")),
        bindings,
        row.getInt("version"),
        Rows.moment(row, "created_at"),
        Rows.moment(row, "updated_at"));
  }

  private static @Nullable SyslogOrigin syslog(List<Binding> bindings, @Nullable String zone) {
    return bindings.stream()
        .filter(binding -> binding.scheme() == Scheme.SYSLOG_HOST)
        .map(binding -> new SyslogOrigin(binding.host(), binding.address(), zone))
        .findFirst()
        .orElse(null);
  }

  private static @Nullable TlsOrigin tls(
      List<Binding> bindings, @Nullable UUID authority, @Nullable String zone) {
    return bindings.stream()
        .filter(binding -> binding.scheme() == Scheme.TLS_CN)
        .map(binding -> new TlsOrigin(authority, binding.user(), zone))
        .findFirst()
        .orElse(null);
  }

  private static List<Binding> bindings(ResultSet row) throws SQLException {
    if (row.getArray("schemes") == null) {
      return List.of();
    }
    String[] generations = (String[]) row.getArray("generations").getArray();
    Timestamp[] seen = (Timestamp[]) row.getArray("seen").getArray();
    String[] schemes = (String[]) row.getArray("schemes").getArray();
    String[] values = (String[]) row.getArray("bound").getArray();
    String[] secrets = (String[]) row.getArray("secrets").getArray();
    List<Binding> bindings = new ArrayList<>(schemes.length);
    for (int number = 0; number < schemes.length; number++) {
      bindings.add(
          new Binding(
              Generation.valueOf(generations[number]),
              Scheme.valueOf(schemes[number]),
              values[number],
              secrets[number],
              seen[number] == null ? null : seen[number].toInstant()));
    }
    return bindings;
  }
}
