package dev.faultline.platform.messaging;

import dev.faultline.platform.messaging.Sender.Refused;
import dev.faultline.platform.messaging.Sender.Row;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tags;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.core.type.TypeReference;

final class Relay implements Runnable {

  interface Connections {
    Connection open() throws SQLException;
  }

  enum Outcome {
    NOTHING_WAITS,
    MORE_WAITS,
    HELD_UP
  }

  private static final Logger LOG = LoggerFactory.getLogger(Relay.class);
  private static final int BATCH = 500;
  private static final int BATCH_BYTES = 8 * 1024 * 1024;
  private static final Duration BETWEEN_READS = Duration.ofMillis(100);
  private static final Duration AFTER_A_FAILURE = Duration.ofSeconds(1);
  private static final Duration BETWEEN_MEASUREMENTS = Duration.ofSeconds(15);
  private static final TypeReference<Map<String, String>> HEADERS = new TypeReference<>() {};
  private static final String LEAD =
      "select pg_try_advisory_lock(hashtext('outbox-relay'), hashtext(?))";
  private static final String WAITING =
      """
      with waiting as materialized (
        select seq, id, payload_bytes
          from outbox_event
         where broker = ? and published_at is null
           and not exists (
             select from unnest(?::text[], ?::text[], ?::bigint[]) as held (topic, msg_key, seq)
              where held.topic = outbox_event.topic
                and (held.msg_key is null or held.msg_key = outbox_event.msg_key)
                and held.seq <= outbox_event.seq)
         order by seq
         limit ?),
      measured as (
        select id, sum(payload_bytes) over (order by seq) - payload_bytes as before from waiting)
      select seq, id, tenant_id, topic, msg_key, type, payload::text as payload,
             headers::text as headers
        from measured join outbox_event using (id)
       where before < ?
       order by seq
      """;
  private static final String MARK = "update outbox_event set published_at = ? where id = any(?)";
  private static final String OLDEST =
      """
      select created_at from outbox_event
       where broker = ? and published_at is null
       order by seq limit 1
      """;

  private final String broker;
  private final Connections connections;
  private final Sender sender;
  private final Clock clock;
  private final Consumer<Duration> lag;
  private final Waiting held = new Waiting();

  Relay(
      String broker, Connections connections, Sender sender, Clock clock, Consumer<Duration> lag) {
    this.broker = broker;
    this.connections = connections;
    this.sender = sender;
    this.clock = clock;
    this.lag = lag;
  }

  static Relay watched(
      String broker, Connections connections, Sender sender, MeterRegistry metrics, Clock clock) {
    AtomicReference<Duration> lag = new AtomicReference<>(Duration.ZERO);
    metrics.gauge(
        "faultline.outbox.lag.seconds",
        Tags.of("broker", broker),
        lag,
        age -> age.get().toMillis() / 1000.0);
    return new Relay(broker, connections, sender, clock, lag::set);
  }

  @Override
  public void run() {
    while (!Thread.currentThread().isInterrupted()) {
      try (Connection connection = connections.open()) {
        lead(connection);
      } catch (InterruptedException stopped) {
        Thread.currentThread().interrupt();
      } catch (SQLException | RuntimeException | Error outage) {
        LOG.warn("the relay for {} begins again: {}", broker, outage.toString());
        pause(AFTER_A_FAILURE);
      }
    }
  }

  private void lead(Connection connection) throws SQLException, InterruptedException {
    while (!takesTheLead(connection)) {
      Thread.sleep(AFTER_A_FAILURE);
    }
    Instant measured = Instant.MIN;
    while (true) {
      if (measured.isBefore(clock.instant().minus(BETWEEN_MEASUREMENTS))) {
        measured = clock.instant();
        lag.accept(lag(connection));
      }
      Thread.sleep(
          switch (relayOnce(connection)) {
            case NOTHING_WAITS -> BETWEEN_READS;
            case MORE_WAITS -> Duration.ZERO;
            case HELD_UP -> AFTER_A_FAILURE;
          });
    }
  }

  boolean takesTheLead(Connection connection) throws SQLException {
    try (PreparedStatement lead = connection.prepareStatement(LEAD)) {
      lead.setString(1, broker);
      try (ResultSet answer = lead.executeQuery()) {
        return answer.next() && answer.getBoolean(1);
      }
    }
  }

  Outcome relayOnce(Connection connection) throws SQLException {
    Instant begun = clock.instant();
    held.forgetPast(begun);
    List<Row> rows = waiting(connection, held.at(begun));
    if (rows.isEmpty()) {
      return Outcome.NOTHING_WAITS;
    }
    Sender.Result result = sender.send(rows);
    if (!result.sent().isEmpty()) {
      mark(connection, result.sent());
    }
    Instant refused = clock.instant();
    result.refused().forEach(one -> held.hold(one, refused));
    return result.refused().isEmpty() && result.sent().size() < rows.size()
        ? Outcome.HELD_UP
        : Outcome.MORE_WAITS;
  }

  private List<Row> waiting(Connection connection, List<Refused> without) throws SQLException {
    try (PreparedStatement read = connection.prepareStatement(WAITING)) {
      read.setString(1, broker);
      read.setArray(
          2, connection.createArrayOf("text", without.stream().map(Refused::topic).toArray()));
      read.setArray(
          3, connection.createArrayOf("text", without.stream().map(Refused::key).toArray()));
      read.setArray(
          4, connection.createArrayOf("bigint", without.stream().map(Refused::from).toArray()));
      read.setInt(5, BATCH);
      read.setInt(6, BATCH_BYTES);
      try (ResultSet row = read.executeQuery()) {
        List<Row> rows = new ArrayList<>();
        while (row.next()) {
          rows.add(
              new Row(
                  row.getLong("seq"),
                  row.getObject("id", UUID.class),
                  row.getObject("tenant_id", UUID.class),
                  row.getString("topic"),
                  row.getString("msg_key"),
                  row.getString("type"),
                  row.getString("payload"),
                  Message.JSON.readValue(row.getString("headers"), HEADERS)));
        }
        return rows;
      }
    }
  }

  private void mark(Connection connection, List<Row> rows) throws SQLException {
    try (PreparedStatement mark = connection.prepareStatement(MARK)) {
      mark.setTimestamp(1, Timestamp.from(clock.instant()));
      mark.setArray(2, connection.createArrayOf("uuid", rows.stream().map(Row::id).toArray()));
      mark.executeUpdate();
    }
  }

  private Duration lag(Connection connection) throws SQLException {
    try (PreparedStatement oldest = connection.prepareStatement(OLDEST)) {
      oldest.setString(1, broker);
      try (ResultSet answer = oldest.executeQuery()) {
        Timestamp since = answer.next() ? answer.getTimestamp(1) : null;
        return since == null ? Duration.ZERO : Duration.between(since.toInstant(), clock.instant());
      }
    }
  }

  private static void pause(Duration time) {
    try {
      Thread.sleep(time);
    } catch (InterruptedException stopped) {
      Thread.currentThread().interrupt();
    }
  }
}
