package dev.faultline.intake.adapter.out.jdbc;

import dev.faultline.intake.application.AccountBook;
import dev.faultline.intake.application.Accounts;
import dev.faultline.intake.domain.Loss;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
@Transactional(readOnly = true)
class JdbcAccountBook implements AccountBook {

  private final JdbcClient database;
  private final JdbcClient platform;

  JdbcAccountBook(JdbcClient database, @Qualifier("platformDatabase") DataSource platformDatabase) {
    this.database = database;
    platform = JdbcClient.create(platformDatabase);
  }

  @Override
  public List<Line> perMinute(Instant from, Instant to, @Nullable UUID source) {
    return database
        .sql(
            """
            select minute, sum(received) as received, sum(published) as published,
                   sum(folded) as folded, sum(spooled) as spooled, sum(rejected) as rejected,
                   sum(dropped) as dropped, bool_or(gap) as gap
              from intake_account_minute
             where minute >= :from and minute < :to
               and (:source::uuid is null or source_id = :source::uuid)
             group by minute order by minute limit 1440
            """)
        .param("from", Timestamp.from(from))
        .param("to", Timestamp.from(to))
        .param("source", source)
        .query(
            (row, number) ->
                new Line(
                    Rows.moment(row, "minute"),
                    row.getLong("received"),
                    row.getLong("published"),
                    row.getLong("folded"),
                    row.getLong("spooled"),
                    row.getLong("rejected"),
                    row.getLong("dropped"),
                    row.getBoolean("gap")))
        .list();
  }

  @Override
  @Transactional(transactionManager = "platformTransactions", readOnly = true)
  public List<Unowned> unowned(Instant from, Instant to) {
    return platform
        .sql(
            """
            select minute, sum(rejected) as unregistered,
                   sum(dropped) filter (where source_id = :nobody) as damaged,
                   sum(dropped) filter (where source_id = :socket) as thrown
              from intake_account_minute
             where minute >= :from and minute < :to and source_id in (:nobody, :socket)
             group by minute order by minute limit 1440
            """)
        .param("from", Timestamp.from(from))
        .param("to", Timestamp.from(to))
        .param("nobody", Accounts.NOBODY)
        .param("socket", Accounts.SOCKET)
        .query(
            (row, number) ->
                new Unowned(
                    Rows.moment(row, "minute"),
                    row.getLong("unregistered"),
                    row.getLong("damaged"),
                    row.getLong("thrown")))
        .list();
  }

  @Override
  public List<Lost> losses(Instant from, Instant to) {
    return database
        .sql(
            """
            select l.id, l.source_id, s.name, l.reason, l.from_at, l.to_at, l.count
              from loss_record l
              left join event_source s on s.tenant_id = l.tenant_id and s.id = l.source_id
             where l.to_at >= :from and l.from_at < :to
             order by l.to_at desc, l.id limit 1000
            """)
        .param("from", Timestamp.from(from))
        .param("to", Timestamp.from(to))
        .query(
            (row, number) ->
                new Lost(
                    row.getObject("id", UUID.class),
                    row.getObject("source_id", UUID.class),
                    row.getString("name"),
                    Loss.Reason.valueOf(row.getString("reason")),
                    Rows.moment(row, "from_at"),
                    Rows.moment(row, "to_at"),
                    row.getObject("count", Long.class)))
        .list();
  }
}
