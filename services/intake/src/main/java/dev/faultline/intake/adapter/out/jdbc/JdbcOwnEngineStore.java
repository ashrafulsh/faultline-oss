package dev.faultline.intake.adapter.out.jdbc;

import dev.faultline.intake.application.OwnEngineStore;
import dev.faultline.intake.domain.EngineId;
import dev.faultline.intake.domain.OwnEngine;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
@Transactional
class JdbcOwnEngineStore implements OwnEngineStore {

  private final JdbcClient database;

  JdbcOwnEngineStore(JdbcClient database) {
    this.database = database;
  }

  @Override
  public OwnEngine start(String instance, EngineId ifNew) {
    return database
        .sql(
            """
            insert into intake_engine as known (instance, engine_id, boots, updated_at)
            values (?, ?, 1, now())
            on conflict (instance) do update set boots = known.boots + 1, updated_at = now()
            returning engine_id, boots
            """)
        .params(instance, ifNew.bytes())
        .query(
            (row, number) ->
                new OwnEngine(EngineId.of(row.getBytes("engine_id")), row.getInt("boots")))
        .single();
  }

  @Override
  public boolean has(EngineId engine) {
    return database
        .sql("select exists (select from intake_engine where engine_id = ?)")
        .param(engine.bytes())
        .query(Boolean.class)
        .single();
  }
}
