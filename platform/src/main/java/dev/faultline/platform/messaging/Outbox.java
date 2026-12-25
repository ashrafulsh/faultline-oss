package dev.faultline.platform.messaging;

import dev.faultline.platform.Uuid7;
import dev.faultline.platform.telemetry.Traces;
import dev.faultline.platform.tenancy.TenantContext;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionSynchronizationManager;

public final class Outbox {

  static final String QUEUE = "rmq:";
  private static final int LARGEST_PAYLOAD = 1_000_000;
  private static final String INSERT =
      """
      insert into outbox_event
        (id, broker, tenant_id, topic, msg_key, type, payload, payload_bytes, headers, created_at)
      values (?, ?, ?, ?, ?, ?, ?::json, ?, ?::jsonb, ?)
      """;

  private final JdbcTemplate database;
  private final Clock clock;
  private final Traces traces;

  Outbox(JdbcTemplate database, Clock clock, Traces traces) {
    this.database = database;
    this.clock = clock;
    this.traces = traces;
  }

  public List<UUID> add(List<Event> events) {
    if (!TransactionSynchronizationManager.isActualTransactionActive()) {
      throw new IllegalStateException("a message is written in the transaction of its change");
    }
    UUID tenant =
        TenantContext.current()
            .orElseThrow(() -> new IllegalStateException("a message belongs to a tenant"));
    Instant now = clock.instant();
    String trace = traces.current();
    List<UUID> ids = new ArrayList<>(events.size());
    List<Object[]> rows = new ArrayList<>(events.size());
    for (Event event : events) {
      UUID id = Uuid7.at(now);
      String payload = Message.JSON.writeValueAsString(event.data());
      ids.add(id);
      rows.add(
          new Object[] {
            id,
            event.topic().startsWith(QUEUE) ? "RABBIT" : "KAFKA",
            tenant,
            event.topic(),
            keyOf(tenant, event),
            event.type(),
            payload,
            sizeOf(event, payload),
            Message.JSON.writeValueAsString(headers(event, trace)),
            Timestamp.from(now)
          });
    }
    database.batchUpdate(INSERT, rows);
    return ids;
  }

  private static Map<String, String> headers(Event event, @Nullable String trace) {
    Map<String, String> headers = new LinkedHashMap<>();
    headers.put(Headers.SCHEMA_VERSION, Integer.toString(event.schemaVersion()));
    headers.put(Headers.OCCURRED_AT, event.occurredAt().toString());
    if (trace != null) {
      headers.put(Traces.HEADER, trace);
    }
    return headers;
  }

  private static String keyOf(UUID tenant, Event event) {
    if (!Headers.belongsTo(event.key(), tenant)) {
      throw new IllegalArgumentException(
          "the key of " + event.type() + " does not begin with the tenant");
    }
    return event.key();
  }

  private static int sizeOf(Event event, String payload) {
    if (event.topic().startsWith(QUEUE)
        && !TenantContext.current()
            .map(UUID::toString)
            .equals(Optional.of(Message.JSON.readTree(payload).path("tenantId").asString("")))) {
      throw new IllegalArgumentException("the job " + event.type() + " does not name the tenant");
    }
    int bytes = payload.getBytes(StandardCharsets.UTF_8).length;
    if (bytes > LARGEST_PAYLOAD) {
      throw new IllegalArgumentException(
          "the payload of " + event.type() + " is larger than 1,000,000 bytes");
    }
    return bytes;
  }
}
