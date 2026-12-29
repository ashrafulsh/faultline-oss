package dev.faultline.intake.adapter.out.jdbc;

import dev.faultline.intake.application.SourceStateStore;
import dev.faultline.intake.domain.SourceState;
import dev.faultline.intake.domain.SourceState.Word;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;
import javax.sql.DataSource;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
@Transactional
class JdbcSourceStateStore implements SourceStateStore {

  private final JdbcClient database;
  private final JdbcClient platform;
  private final JdbcClient registry;

  JdbcSourceStateStore(
      JdbcClient database,
      @Qualifier("platformDatabase") DataSource platform,
      @Qualifier("registryDatabase") DataSource registry) {
    this.database = database;
    this.platform = JdbcClient.create(platform);
    this.registry = JdbcClient.create(registry);
  }

  @Override
  @Transactional(transactionManager = "platformTransactions")
  public void heard(Collection<Heard> sources) {
    platform
        .sql(
            """
            insert into source_status as kept
              (source_id, tenant_id, last_seen_at, since, has_heartbeat)
            select source_id, tenant_id, heard_at, heard_at, heartbeat
              from unnest(?::uuid[], ?::uuid[], ?::timestamptz[], ?::boolean[])
                     as more (source_id, tenant_id, heard_at, heartbeat)
            on conflict (source_id) do update
               set last_seen_at = greatest(kept.last_seen_at, excluded.last_seen_at),
                   has_heartbeat = kept.has_heartbeat or excluded.has_heartbeat
            """)
        .param(sources.stream().map(Heard::source).toArray(UUID[]::new))
        .param(sources.stream().map(Heard::tenant).toArray(UUID[]::new))
        .param(sources.stream().map(one -> one.at().toString()).toArray(String[]::new))
        .param(sources.stream().map(Heard::hasHeartbeat).toArray(Boolean[]::new))
        .update();
  }

  @Override
  @Transactional(transactionManager = "registryTransactions", readOnly = true)
  public List<Change> due(Instant now, Instant listeningSince, int most) {
    return registry
        .sql(
            """
            with expected as (
              select coalesce(e.id, s.source_id) as source_id,
                     coalesce(e.tenant_id, s.tenant_id) as tenant_id,
                     e.id is null as is_removed, e.element_id, s.last_seen_at, s.since,
                     coalesce(s.state, 'UNKNOWN') as state, e.updated_at,
                     :now::timestamptz - 3 * make_interval(secs => case when e.enabled
                       then coalesce(e.expected_interval_s, case when s.has_heartbeat then 900 end)
                       end) as latest
                from event_source e full join source_status s on s.source_id = e.id),
            wanted as (
              select *,
                     case when latest is null then 'UNKNOWN'
                          when last_seen_at > latest then 'UP'
                          when greatest(last_seen_at, updated_at, :listening) <= latest then 'SILENT'
                          else state end as next
                from expected)
            select source_id, tenant_id, element_id, is_removed, next, last_seen_at,
                   case next when 'UP' then since when 'SILENT' then coalesce(last_seen_at, since) end
                     as losses_from
              from wanted where next <> state or is_removed
             order by source_id limit :most
            """)
        .param("now", Timestamp.from(now))
        .param("listening", Timestamp.from(listeningSince))
        .param("most", most)
        .query(
            (row, number) ->
                new Change(
                    row.getObject("source_id", UUID.class),
                    row.getObject("tenant_id", UUID.class),
                    row.getObject("element_id", UUID.class),
                    Word.valueOf(row.getString("next")),
                    row.getBoolean("is_removed"),
                    Rows.momentOrNull(row, "last_seen_at"),
                    Rows.momentOrNull(row, "losses_from")))
        .list();
  }

  @Override
  public void store(List<Change> changes, Instant now) {
    List<Change> kept = changes.stream().filter(change -> !change.isRemoved()).toList();
    database
        .sql(
            """
            insert into source_status (source_id, tenant_id, state, since)
            select source_id, tenant_id, state, ?
              from unnest(?::uuid[], ?::uuid[], ?::text[]) as next (source_id, tenant_id, state)
            on conflict (source_id) do update set state = excluded.state, since = excluded.since
            """)
        .param(Timestamp.from(now))
        .param(kept.stream().map(Change::source).toArray(UUID[]::new))
        .param(kept.stream().map(Change::tenant).toArray(UUID[]::new))
        .param(kept.stream().map(change -> change.state().name()).toArray(String[]::new))
        .update();
    database
        .sql("delete from source_status where source_id = any(?)")
        .param(changes.stream().filter(Change::isRemoved).map(Change::source).toArray(UUID[]::new))
        .update();
  }

  private record Lost(UUID source, LossSince loss) {}

  @Override
  @Transactional(readOnly = true)
  public Map<UUID, LossSince> losses(List<Change> changes) {
    return database
        .sql(
            """
            select asked.source_id, min(l.from_at) as from_at, max(l.to_at) as to_at,
                   case when bool_and(l.count is not null) then sum(l.count)::bigint end as count
              from unnest(?::uuid[], ?::timestamptz[]) as asked (source_id, from_at)
              join loss_record l
                on l.to_at >= asked.from_at
               and (l.source_id = asked.source_id or l.source_id is null)
             group by asked.source_id
            """)
        .param(changes.stream().map(Change::source).toArray(UUID[]::new))
        .param(changes.stream().map(change -> text(change.lossesFrom())).toArray(String[]::new))
        .query(
            (row, number) ->
                new Lost(
                    row.getObject("source_id", UUID.class),
                    new LossSince(
                        row.getObject("count", Long.class),
                        Rows.moment(row, "from_at"),
                        Rows.moment(row, "to_at"))))
        .stream()
        .collect(Collectors.toMap(Lost::source, Lost::loss));
  }

  private static @Nullable String text(@Nullable Instant at) {
    return at == null ? null : at.toString();
  }

  @Override
  @Transactional(readOnly = true)
  public List<SourceState.Silent> silent(int most) {
    return database
        .sql(
            """
            select e.id, e.name, e.element_id, s.since, s.last_seen_at
              from source_status s join event_source e on e.tenant_id = s.tenant_id and e.id = s.source_id
             where s.state = 'SILENT' order by s.since, e.id limit ?
            """)
        .param(most)
        .query(
            (row, number) ->
                new SourceState.Silent(
                    row.getObject("id", UUID.class),
                    row.getString("name"),
                    row.getObject("element_id", UUID.class),
                    Rows.moment(row, "since"),
                    Rows.momentOrNull(row, "last_seen_at")))
        .list();
  }

  @Override
  @Transactional(readOnly = true)
  public Optional<SourceState> find(UUID source) {
    return database
        .sql(
            """
            select e.id, coalesce(s.state, 'UNKNOWN') as state, s.since, s.last_seen_at
              from event_source e left join source_status s on s.source_id = e.id
             where e.id = ?
            """)
        .param(source)
        .query(
            (row, number) ->
                new SourceState(
                    row.getObject("id", UUID.class),
                    Word.valueOf(row.getString("state")),
                    Rows.momentOrNull(row, "since"),
                    Rows.momentOrNull(row, "last_seen_at")))
        .optional();
  }
}
