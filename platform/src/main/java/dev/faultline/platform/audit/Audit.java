package dev.faultline.platform.audit;

import dev.faultline.platform.Uuid7;
import dev.faultline.platform.tenancy.TenantContext;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.transaction.support.TransactionSynchronizationManager;

public final class Audit {

  private final JdbcClient database;
  private final TransactionOperations transaction;
  private final Clock clock;
  private final Attempts attempts = new Attempts();

  Audit(JdbcClient database, TransactionOperations transaction, Clock clock) {
    this.database = database;
    this.transaction = transaction;
    this.clock = clock;
  }

  public void record(
      String action,
      String objectType,
      String objectId,
      @Nullable Object before,
      @Nullable Object after,
      @Nullable String reason) {
    if (!TransactionSynchronizationManager.isActualTransactionActive()) {
      throw new IllegalStateException("an entry is written in the transaction of its change");
    }
    UUID tenant =
        TenantContext.current()
            .orElseThrow(() -> new IllegalStateException("an entry belongs to a tenant"));
    Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
    Caller caller = Caller.current();
    database
        .sql(
            """
            insert into audit_event
              (id, tenant_id, at, actor_id, actor_name, actor_ip, action, object_type, object_id,
               before, after, reason, trace_id)
            values (?, ?, ?, ?, ?, ?::inet, ?, ?, ?, ?::jsonb, ?::jsonb, ?, ?)
            """)
        .params(
            Uuid7.at(now),
            tenant,
            Timestamp.from(now),
            caller.id(),
            caller.name(),
            caller.address(),
            action,
            objectType,
            objectId,
            Masks.json(before),
            Masks.json(after),
            reason,
            caller.trace())
        .update();
  }

  public void recordAttempt(UUID tenant, String action, String objectId, Map<String, ?> after) {
    String attempt = String.join(" ", Caller.current().id(), action, objectId, after.toString());
    Instant now = clock.instant();
    if (attempts.isNew(attempt, now)) {
      recordAlone(tenant, action, "permission", objectId, after);
      attempts.remember(attempt, now);
    }
  }

  private static final class Attempts {

    private static final int REMEMBERED = 1_000;
    private static final Duration QUIET = Duration.ofMinutes(1);

    private final LinkedHashMap<String, Instant> seen = new LinkedHashMap<>();

    synchronized boolean isNew(String attempt, Instant now) {
      Instant last = seen.get(attempt);
      return last == null || Duration.between(last, now).abs().compareTo(QUIET) > 0;
    }

    synchronized void remember(String attempt, Instant now) {
      seen.remove(attempt);
      seen.put(attempt, now);
      if (seen.size() > REMEMBERED) {
        seen.pollFirstEntry();
      }
    }
  }

  public void recordAlone(
      UUID tenant, String action, String objectType, String objectId, @Nullable Object after) {
    TenantContext.run(
        tenant,
        () ->
            transaction.executeWithoutResult(
                begun -> record(action, objectType, objectId, null, after, null)));
  }
}
