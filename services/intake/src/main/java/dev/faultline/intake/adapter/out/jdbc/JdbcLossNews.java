package dev.faultline.intake.adapter.out.jdbc;

import dev.faultline.intake.application.LossNews;
import dev.faultline.intake.domain.Loss;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
@Transactional(transactionManager = "platformTransactions")
class JdbcLossNews implements LossNews {

  private final JdbcClient database;

  JdbcLossNews(@Qualifier("platformDatabase") DataSource database) {
    this.database = JdbcClient.create(database);
  }

  @Override
  @Transactional(transactionManager = "platformTransactions", readOnly = true)
  public List<Unannounced> unannounced(Instant endedBefore, int most) {
    return database
        .sql(
            """
            select id, tenant_id, source_id, element_id, minute, reason, from_at, to_at, count,
                   changed_at
              from loss_record
             where announced_at is null and count is not null and minute < :before
               and tenant_id <> '00000000-0000-0000-0000-000000000000'
             order by minute, id limit :most
            """)
        .param("before", Timestamp.from(endedBefore))
        .param("most", most)
        .query(
            (row, number) ->
                new Unannounced(
                    row.getObject("id", UUID.class),
                    Rows.moment(row, "changed_at"),
                    new Loss(
                        row.getObject("tenant_id", UUID.class),
                        row.getObject("source_id", UUID.class),
                        row.getObject("element_id", UUID.class),
                        Rows.moment(row, "minute"),
                        Loss.Reason.valueOf(row.getString("reason")),
                        Rows.moment(row, "from_at"),
                        Rows.moment(row, "to_at"),
                        row.getLong("count"))))
        .list();
  }

  @Override
  public void announced(List<Unannounced> done) {
    database
        .sql(
            """
            update loss_record set announced_at = now()
              from unnest(?::uuid[], ?::timestamptz[]) as done (id, changed_at)
             where loss_record.id = done.id and loss_record.changed_at = done.changed_at
            """)
        .param(done.stream().map(Unannounced::id).toArray(UUID[]::new))
        .param(done.stream().map(one -> one.changedAt().toString()).toArray(String[]::new))
        .update();
  }
}
