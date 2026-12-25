package dev.faultline.platform.audit;

import dev.faultline.platform.web.Problems;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionOperations;

final class AuditEntries {

  record Filter(
      Instant from,
      Instant to,
      @Nullable String actor,
      @Nullable String action,
      @Nullable String objectId) {}

  record Place(Instant at, UUID id) {}

  record Entry(
      UUID id,
      Instant at,
      @Nullable String actorId,
      @Nullable String actorName,
      @Nullable String actorAddress,
      String action,
      String objectType,
      String objectId,
      @Nullable String before,
      @Nullable String after,
      @Nullable String reason,
      @Nullable String traceId,
      @Nullable Long seq) {}

  record Verdict(
      boolean ok,
      long checked,
      @Nullable Long firstBadSeq,
      long unsealedTooLong,
      @Nullable Long next) {}

  private record Head(long lastSeq, String lastHash, long highest, long late, String hashBefore) {}

  private record Sealed(long seq, String prevHash, String hash, String entry) {}

  private static final int SLICE = 1_000;
  private static final Duration SEALED_WITHIN = Duration.ofSeconds(60);
  private static final Duration PATIENCE = Duration.ofSeconds(5);

  private final JdbcClient database;
  private final TransactionOperations transaction;
  private final Clock clock;

  AuditEntries(JdbcClient database, TransactionOperations transaction, Clock clock) {
    this.database = database;
    this.transaction = transaction;
    this.clock = clock;
  }

  List<Entry> newest(Filter filter, @Nullable Place before, int most) {
    return transaction.execute(
        begun ->
            database
                .sql(
                    """
                    select id, at, actor_id, actor_name, host(actor_ip) as address, action,
                           object_type, object_id, before::text as before, after::text as after,
                           reason, trace_id, seq
                      from audit_event
                     where at >= :from and at < :to
                       and (:actor::text is null or actor_name = :actor)
                       and (:action::text is null or action = :action)
                       and (:object::text is null or object_id = :object)
                       and (:id::uuid is null or (at, id) < (:at::timestamptz, :id::uuid))
                     order by at desc, id desc
                     limit :most
                    """)
                .param("from", Timestamp.from(filter.from()))
                .param("to", Timestamp.from(filter.to()))
                .param("actor", filter.actor())
                .param("action", filter.action())
                .param("object", filter.objectId())
                .param("at", before == null ? null : before.at().toString())
                .param("id", before == null ? null : before.id().toString())
                .param("most", most)
                .query(AuditEntries::entry)
                .list());
  }

  private static Entry entry(ResultSet row, int number) throws SQLException {
    return new Entry(
        row.getObject("id", UUID.class),
        row.getObject("at", OffsetDateTime.class).toInstant(),
        row.getString("actor_id"),
        row.getString("actor_name"),
        row.getString("address"),
        row.getString("action"),
        row.getString("object_type"),
        row.getString("object_id"),
        row.getString("before"),
        row.getString("after"),
        row.getString("reason"),
        row.getString("trace_id"),
        row.getObject("seq", Long.class));
  }

  Verdict verify(long after) {
    Instant deadline = clock.instant().plus(PATIENCE);
    Head head = transaction.execute(begun -> head(after));
    if (after > head.lastSeq()) {
      throw Problems.refusal(
          HttpStatus.UNPROCESSABLE_CONTENT, "validation", "after is higher than the last number");
    }
    String previous = head.hashBefore();
    long done = after;
    List<Sealed> slice;
    do {
      slice = slice(done, head.lastSeq());
      for (Sealed row : slice) {
        if (row.seq() != done + 1
            || !row.prevHash().equals(previous)
            || !row.hash().equals(expected(row, previous))) {
          return new Verdict(false, done - after, row.seq(), head.late(), null);
        }
        previous = row.hash();
        done++;
      }
    } while (slice.size() == SLICE && !clock.instant().isAfter(deadline));
    if (slice.size() == SLICE) {
      return new Verdict(head.late() == 0, done - after, null, head.late(), done);
    }
    boolean whole =
        done == head.lastSeq()
            && previous.equals(head.lastHash())
            && head.highest() == head.lastSeq();
    return new Verdict(
        whole && head.late() == 0, done - after, whole ? null : done + 1, head.late(), null);
  }

  private static String expected(Sealed row, String previous) {
    Map<String, Object> fields = Chain.fields(row.entry());
    return Chain.next(previous, fields);
  }

  private Head head(long after) {
    return database
        .sql(
            """
            select coalesce(h.last_seq, 0) as last_seq, coalesce(h.last_hash, :start) as last_hash,
                   (select coalesce(max(seq), 0) from audit_event) as highest,
                   (select count(*) from audit_event where seq is null and (at < :late or at > :early)) as late,
                   coalesce((select hash from audit_event where seq = :after), :start) as hash_before
              from (select) one left join audit_seal h on true
            """)
        .param("start", Chain.START)
        .param("late", Timestamp.from(clock.instant().minus(SEALED_WITHIN)))
        .param("early", Timestamp.from(clock.instant().plus(SEALED_WITHIN)))
        .param("after", after)
        .query(Head.class)
        .single();
  }

  private List<Sealed> slice(long after, long last) {
    return transaction.execute(
        begun ->
            database
                .sql(
                    "select e.seq, e.prev_hash, e.hash, "
                        + Chain.ROW
                        + " as entry from audit_event e"
                        + " where e.seq > ? and e.seq <= ? order by e.seq limit ?")
                .params(after, last, SLICE)
                .query(Sealed.class)
                .list());
  }
}
