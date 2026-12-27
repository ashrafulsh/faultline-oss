package dev.faultline.intake.adapter.out.jdbc;

import dev.faultline.intake.application.QuarantineShelf;
import dev.faultline.intake.domain.QuarantinedEvent;
import dev.faultline.intake.domain.Rejection;
import dev.faultline.intake.domain.SourceChannel;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
@Transactional(transactionManager = "platformTransactions")
class JdbcQuarantineShelf implements QuarantineShelf {

  private final JdbcClient database;

  JdbcQuarantineShelf(@Qualifier("platformDatabase") DataSource database) {
    this.database = JdbcClient.create(database);
  }

  @Override
  @Transactional(transactionManager = "platformTransactions", readOnly = true)
  public List<QuarantinedEvent> newest(Place before, int most) {
    return database
        .sql(
            """
            select id, received_at, host(address) as address, channel, identity, reason, sample
              from quarantined_event
             where (received_at, id) < (?, ?)
             order by received_at desc, id desc limit ?
            """)
        .params(Timestamp.from(before.receivedAt()), before.id(), most)
        .query(
            (row, number) ->
                new QuarantinedEvent(
                    row.getObject("id", UUID.class),
                    Rows.moment(row, "received_at"),
                    row.getString("address"),
                    SourceChannel.valueOf(row.getString("channel")),
                    row.getString("identity"),
                    Rejection.valueOf(row.getString("reason").toUpperCase(Locale.ROOT)),
                    row.getBytes("sample")))
        .list();
  }

  @Override
  public void removeBefore(Instant oldest) {
    database
        .sql("delete from quarantined_event where received_at < ?")
        .param(Timestamp.from(oldest))
        .update();
  }
}
