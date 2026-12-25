package dev.faultline.platform.audit;

import dev.faultline.platform.telemetry.Lag;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionOperations;

final class Sealer {

  private record Head(long lastSeq, String lastHash) {}

  private record Waiting(UUID id, String entry) {}

  private static final Logger LOG = LoggerFactory.getLogger(Sealer.class);
  private static final int BATCH = 1_000;

  private final JdbcClient database;
  private final TransactionOperations transaction;

  Sealer(JdbcClient database, TransactionOperations transaction) {
    this.database = database;
    this.transaction = transaction;
  }

  void sealAll() {
    try {
      tenantsThatWait().forEach(this::sealAll);
    } catch (RuntimeException outage) {
      LOG.warn("audit entries wait for their seal: {}", outage.toString());
    }
  }

  private List<UUID> tenantsThatWait() {
    return database
        .sql("select distinct tenant_id from audit_event where seq is null limit 1000")
        .query(UUID.class)
        .list();
  }

  void sealAll(UUID tenant) {
    try {
      int sealed;
      do {
        sealed = transaction.execute(begun -> seal(tenant));
      } while (sealed == BATCH);
    } catch (RuntimeException failure) {
      LOG.warn("audit entries of {} wait for their seal: {}", tenant, failure.toString());
    }
  }

  private int seal(UUID tenant) {
    Head head = lock(tenant);
    List<Waiting> entries = waiting(tenant);
    if (entries.isEmpty()) {
      return 0;
    }
    List<Long> numbers = new ArrayList<>(entries.size());
    List<String> previous = new ArrayList<>(entries.size());
    List<String> hashes = new ArrayList<>(entries.size());
    long seq = head.lastSeq();
    String hash = head.lastHash();
    for (Waiting entry : entries) {
      seq++;
      Map<String, Object> fields = Chain.fields(entry.entry());
      fields.put("seq", seq);
      numbers.add(seq);
      previous.add(hash);
      hash = Chain.next(hash, fields);
      hashes.add(hash);
    }
    database
        .sql(
            """
            with marked as (
              update audit_event e
                 set seq = sealed.seq, prev_hash = sealed.prev_hash, hash = sealed.hash
                from unnest(?::uuid[], ?::bigint[], ?::text[], ?::text[])
                  as sealed (id, seq, prev_hash, hash)
               where e.id = sealed.id)
            update audit_seal set last_seq = ?, last_hash = ? where tenant_id = ?
            """)
        .params(
            entries.stream().map(Waiting::id).toArray(UUID[]::new),
            numbers.toArray(Long[]::new),
            previous.toArray(String[]::new),
            hashes.toArray(String[]::new),
            seq,
            hash,
            tenant)
        .update();
    return entries.size();
  }

  private Head lock(UUID tenant) {
    return database
        .sql(
            """
            insert into audit_seal as head (tenant_id, last_seq, last_hash) values (?, 0, ?)
            on conflict (tenant_id) do update set last_seq = head.last_seq
            returning last_seq, last_hash
            """)
        .params(tenant, Chain.START)
        .query(Head.class)
        .single();
  }

  private List<Waiting> waiting(UUID tenant) {
    return database
        .sql(
            "select e.id, "
                + Chain.ROW
                + " as entry from audit_event e where e.tenant_id = ? and e.seq is null"
                + " order by e.id limit ?")
        .params(tenant, BATCH)
        .query(Waiting.class)
        .list();
  }

  void measure(Lag lag, Clock clock) {
    try {
      lag.is(oldestWithoutASeal(clock));
    } catch (RuntimeException outage) {
      lag.isUnknown();
      LOG.warn("nobody knows whether audit entries wait for their seal: {}", outage.toString());
    }
  }

  Duration oldestWithoutASeal(Clock clock) {
    return database
        .sql("select min(at) from audit_event where seq is null")
        .query((row, number) -> row.getTimestamp(1))
        .optional()
        .map(oldest -> Duration.between(oldest.toInstant(), clock.instant()))
        .filter(Duration::isPositive)
        .orElse(Duration.ZERO);
  }

  void logHeads() {
    try {
      database
          .sql("select tenant_id, last_seq, last_hash from audit_seal order by tenant_id")
          .query(
              row -> {
                LOG.info(
                    "audit head of {}: {} {}",
                    row.getString("tenant_id"),
                    row.getLong("last_seq"),
                    row.getString("last_hash"));
              });
    } catch (RuntimeException outage) {
      LOG.warn("the audit heads were not logged: {}", outage.toString());
    }
  }
}
