package dev.faultline.fault.adapter.out.jdbc;

import dev.faultline.fault.application.SliceEvents;
import dev.faultline.fault.domain.SliceEvent;
import java.time.OffsetDateTime;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.IntFunction;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
@Transactional
class JdbcSliceEvents implements SliceEvents {

  private final JdbcClient database;

  JdbcSliceEvents(JdbcClient database) {
    this.database = database;
  }

  @Override
  public void add(Collection<SliceEvent> events) {
    if (events.isEmpty()) {
      return;
    }
    database
        .sql(
            """
            insert into slice_event (id, tenant_id, received_at, body)
            select * from unnest(?::uuid[], ?::uuid[], ?::timestamptz[], ?::text[])
            on conflict (tenant_id, id) do nothing
            """)
        .param(column(events, SliceEvent::id, UUID[]::new))
        .param(column(events, SliceEvent::tenantId, UUID[]::new))
        .param(column(events, event -> event.receivedAt().toString(), String[]::new))
        .param(column(events, SliceEvent::body, String[]::new))
        .update();
  }

  @Override
  @Transactional(readOnly = true)
  public List<SliceEvent> newest(int limit) {
    return database
        .sql(
            """
            select id, tenant_id, received_at, body
              from slice_event
             order by received_at desc, id desc
             limit ?
            """)
        .param(limit)
        .query(
            (row, number) ->
                new SliceEvent(
                    row.getObject("id", UUID.class),
                    row.getObject("tenant_id", UUID.class),
                    row.getObject("received_at", OffsetDateTime.class).toInstant(),
                    row.getString("body")))
        .list();
  }

  private static <T> T[] column(
      Collection<SliceEvent> events, Function<SliceEvent, T> value, IntFunction<T[]> array) {
    return events.stream().map(value).toArray(array);
  }
}
