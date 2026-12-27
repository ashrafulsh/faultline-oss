package dev.faultline.intake.adapter.out.jdbc;

import dev.faultline.intake.application.ClockStore;
import dev.faultline.intake.domain.EngineClock;
import dev.faultline.intake.domain.EngineId;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.ToIntFunction;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
@Transactional
class JdbcClockStore implements ClockStore {

  private final JdbcClient database;

  JdbcClockStore(JdbcClient database) {
    this.database = database;
  }

  @Override
  public void keep(UUID tenant, Map<EngineId, Heard> heard) {
    List<EngineId> engines = heard.keySet().stream().toList();
    List<Heard> clocks = engines.stream().map(heard::get).toList();
    String[] seen =
        clocks.stream().map(one -> one.clock().seenAt().toString()).toArray(String[]::new);
    database
        .sql(
            """
            with heard as (
              select o.engine_id, o.tenant_id, n.boots, n.seconds, n.latest, n.seen
                from unnest(:engines::text[], :sources::uuid[], :boots::int[], :seconds::int[],
                            :latest::int[], :seen::timestamptz[])
                       as n (engine, source, boots, seconds, latest, seen)
                join engine_owner o
                  on o.engine_id = decode(n.engine, 'hex') and o.source_id = n.source
            ), first as (
              update engine_owner o set first_authenticated_at = heard.seen
                from heard
               where o.engine_id = heard.engine_id and o.first_authenticated_at is null
            )
            insert into engine_time as known
              (engine_id, tenant_id, boots, engine_time, latest_received, seen_at)
            select engine_id, tenant_id, boots, seconds, latest, seen from heard
            on conflict (engine_id) do update
               set boots = excluded.boots, engine_time = excluded.engine_time,
                   latest_received = excluded.latest_received, seen_at = excluded.seen_at
            """)
        .param("engines", engines.stream().map(EngineId::hex).toArray(String[]::new))
        .param("sources", clocks.stream().map(Heard::source).toArray(UUID[]::new))
        .param("boots", numbers(clocks, EngineClock::boots))
        .param("seconds", numbers(clocks, EngineClock::seconds))
        .param("latest", numbers(clocks, EngineClock::latest))
        .param("seen", seen)
        .update();
  }

  @Override
  public void forget(EngineId engine) {
    database.sql("delete from engine_time where engine_id = ?").param(engine.bytes()).update();
  }

  private static Integer[] numbers(List<Heard> clocks, ToIntFunction<EngineClock> value) {
    return clocks.stream().map(one -> value.applyAsInt(one.clock())).toArray(Integer[]::new);
  }
}
