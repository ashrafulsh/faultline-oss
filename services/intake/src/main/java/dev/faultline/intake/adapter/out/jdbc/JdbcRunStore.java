package dev.faultline.intake.adapter.out.jdbc;

import dev.faultline.intake.application.RunStore;
import dev.faultline.intake.application.SpoolPosition;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
@Transactional(transactionManager = "platformTransactions")
class JdbcRunStore implements RunStore {

  private final JdbcClient database;

  JdbcRunStore(@Qualifier("platformDatabase") DataSource database) {
    this.database = JdbcClient.create(database);
  }

  @Override
  @Transactional(transactionManager = "platformTransactions", readOnly = true)
  public Map<String, SpoolPosition> positions(String instance) {
    Map<String, SpoolPosition> perLane = new HashMap<>();
    database
        .sql("select lane, file, position from spool_position where instance = ?")
        .param(instance)
        .query(
            row -> {
              perLane.put(
                  row.getString("lane"),
                  new SpoolPosition(row.getLong("file"), row.getLong("position")));
            });
    return perLane;
  }

  @Override
  public void begin(UUID run, String instance, Instant started, Instant listening) {
    database
        .sql(
            """
            insert into intake_run
              (id, instance, started_at, last_flush_at, safe_until, listening_at, gap_from)
            values (:run, :instance, :started, :listening, :started, :listening,
                    (select least(safe_until, last_flush_at) from intake_run
                      where instance = :instance order by started_at desc limit 1))
            """)
        .param("run", run)
        .param("instance", instance)
        .param("started", Timestamp.from(started))
        .param("listening", Timestamp.from(listening))
        .update();
    database
        .sql(
            """
            insert into loss_record (tenant_id, minute, from_at, to_at, reason)
            select tenant_id, date_trunc('minute', gap_from), gap_from, listening_at, 'RESTART_GAP'
              from tenant_ref cross join intake_run
             where status = 'ACTIVE' and id = ? and gap_from <= listening_at
            """)
        .param(run)
        .update();
    database
        .sql(
            """
            update intake_account_minute set gap = true
              from intake_run
             where id = ? and minute between date_trunc('minute', gap_from) and listening_at
            """)
        .param(run)
        .update();
  }

  @Override
  public void close(UUID run, Instant at) {
    database
        .sql("update intake_run set closed_at = ?, clean = true where id = ?")
        .param(Timestamp.from(at))
        .param(run)
        .update();
  }
}
