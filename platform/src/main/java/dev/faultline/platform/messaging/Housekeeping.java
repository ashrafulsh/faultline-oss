package dev.faultline.platform.messaging;

import dev.faultline.platform.tenancy.Tenant;
import dev.faultline.platform.tenancy.TenantContext;
import dev.faultline.platform.tenancy.TenantDirectory;
import dev.faultline.platform.web.IdempotentCalls;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionTemplate;

final class Housekeeping {

  private static final Logger LOG = LoggerFactory.getLogger(Housekeeping.class);
  private static final int CHUNK = 5_000;
  private static final Duration OUTBOX_KEPT = Duration.ofHours(24);
  private static final Duration INBOX_KEPT = Duration.ofDays(8);
  private static final String SENT =
      """
      delete from outbox_event where id in (
        select id from outbox_event where published_at < ? order by published_at limit ?)
      """;
  private static final String SEEN =
      """
      delete from inbox_message where (consumer, message_id) in (
        select consumer, message_id from inbox_message where processed_at < ?
         order by processed_at limit ?)
      """;

  private static final String ANSWERED =
      """
      delete from idempotency_key where (actor, key) in (
        select actor, key from idempotency_key where created_at < ? order by created_at limit ?)
      """;

  private final JdbcClient database;
  private final TransactionTemplate transaction;
  private final TenantDirectory tenants;
  private final Clock clock;

  Housekeeping(
      JdbcClient database, TransactionTemplate transaction, TenantDirectory tenants, Clock clock) {
    this.database = database;
    this.transaction = transaction;
    this.tenants = tenants;
    this.clock = clock;
  }

  void tidy() {
    Instant now = clock.instant();
    Stream.concat(tenants.all().stream(), Stream.of(Tenant.PLATFORM))
        .forEach(
            tenant -> {
              try {
                TenantContext.run(tenant, () -> tidy(now));
              } catch (DataAccessException | TransactionException notNow) {
                LOG.warn("old rows of {} stay for another hour: {}", tenant, notNow.toString());
              }
            });
  }

  private void tidy(Instant now) {
    inChunks(SENT, now.minus(OUTBOX_KEPT));
    inChunks(SEEN, now.minus(INBOX_KEPT));
    inChunks(ANSWERED, now.minus(IdempotentCalls.KEPT));
  }

  private void inChunks(String statement, Instant before) {
    int gone;
    do {
      gone =
          transaction.execute(
              status -> database.sql(statement).params(Timestamp.from(before), CHUNK).update());
    } while (gone == CHUNK);
  }
}
