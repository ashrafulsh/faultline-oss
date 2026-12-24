package dev.faultline.fault;

import dev.faultline.fault.application.SliceEvents;
import dev.faultline.fault.domain.SliceEvent;
import dev.faultline.platform.tenancy.TenantContext;
import dev.faultline.platformtest.TenantIsolation;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.transaction.support.TransactionOperations;

@ContextConfiguration(initializers = FaultServices.class)
class TenantIsolationIT extends TenantIsolation {

  private static final String SENT =
      """
      insert into outbox_event
        (id, broker, tenant_id, topic, msg_key, type, payload, payload_bytes, headers, created_at, published_at)
      values (?, 'KAFKA', ?, 'a', 'b', 'c', '{}', 2, '{}', now(), now())
      """;
  private static final String SEEN =
      "insert into inbox_message (consumer, message_id, tenant_id, processed_at) values ('a', ?, ?, now())";

  @Autowired private SliceEvents events;
  @Autowired private JdbcClient database;
  @Autowired private TransactionOperations transactions;

  @Override
  protected void writeOneRowIntoEachTable(UUID tenant) {
    SliceEvent event = new SliceEvent(UUID.randomUUID(), tenant, Instant.EPOCH, "one line");
    TenantContext.run(
        tenant,
        () -> {
          events.add(List.of(event));
          transactions.executeWithoutResult(
              begun -> {
                database.sql(SENT).params(UUID.randomUUID(), tenant).update();
                database.sql(SEEN).params(UUID.randomUUID(), tenant).update();
              });
        });
  }
}
