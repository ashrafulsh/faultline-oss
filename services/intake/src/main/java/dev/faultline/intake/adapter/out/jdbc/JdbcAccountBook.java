package dev.faultline.intake.adapter.out.jdbc;

import dev.faultline.intake.application.AccountBook;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
@Transactional(readOnly = true)
class JdbcAccountBook implements AccountBook {

  private final JdbcClient database;

  JdbcAccountBook(JdbcClient database) {
    this.database = database;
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
}
