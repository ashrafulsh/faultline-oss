package dev.faultline.intake.adapter.out.jdbc;

import dev.faultline.intake.application.QuarantineStore;
import dev.faultline.intake.domain.QuarantinedEvent;
import java.util.Collection;
import java.util.HexFormat;
import java.util.UUID;
import java.util.function.Function;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
@Transactional
class JdbcQuarantineStore implements QuarantineStore {

  private final JdbcClient database;

  JdbcQuarantineStore(JdbcClient database) {
    this.database = database;
  }

  @Override
  public void add(Collection<QuarantinedEvent> events) {
    database
        .sql(
            """
            insert into quarantined_event
              (id, received_at, address, channel, identity, reason, sample)
            select id, received_at, address, channel, identity, reason, decode(sample, 'hex')
              from unnest(?::uuid[], ?::timestamptz[], ?::inet[], ?::text[], ?::text[], ?::text[],
                          ?::text[])
                     as n (id, received_at, address, channel, identity, reason, sample)
            """)
        .param(events.stream().map(QuarantinedEvent::id).toArray(UUID[]::new))
        .param(column(events, event -> event.receivedAt().toString()))
        .param(column(events, QuarantinedEvent::address))
        .param(column(events, event -> event.channel().name()))
        .param(column(events, QuarantinedEvent::identity))
        .param(column(events, event -> event.reason().word()))
        .param(
            column(
                events,
                event -> event.sample() == null ? null : HexFormat.of().formatHex(event.sample())))
        .update();
  }

  private static String[] column(
      Collection<QuarantinedEvent> events, Function<QuarantinedEvent, String> value) {
    return events.stream().map(value).toArray(String[]::new);
  }
}
