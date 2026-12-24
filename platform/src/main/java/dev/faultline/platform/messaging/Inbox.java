package dev.faultline.platform.messaging;

import java.sql.Timestamp;
import java.time.Clock;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;

final class Inbox {

  private final JdbcClient database;
  private final Clock clock;

  Inbox(JdbcClient database, Clock clock) {
    this.database = database;
    this.clock = clock;
  }

  Set<UUID> unseen(String consumer, UUID tenant, List<UUID> messages) {
    return new HashSet<>(
        database
            .sql(
                """
                insert into inbox_message (consumer, message_id, tenant_id, processed_at)
                select ?, id, ?, ? from unnest(?) as id order by id
                on conflict do nothing
                returning message_id
                """)
            .params(
                consumer, tenant, Timestamp.from(clock.instant()), messages.toArray(UUID[]::new))
            .query(UUID.class)
            .list());
  }
}
