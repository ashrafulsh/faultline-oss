package dev.faultline.fault;

import dev.faultline.fault.application.SliceEvents;
import dev.faultline.fault.domain.SliceEvent;
import dev.faultline.platform.tenancy.TenantContext;
import dev.faultline.platformtest.TenantIsolation;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.transaction.support.TransactionOperations;

@ContextConfiguration(initializers = FaultServices.class)
class TenantIsolationIT extends TenantIsolation {

  @Autowired private SliceEvents events;
  @Autowired private TransactionOperations transactions;

  @Override
  protected void writeOneRowIntoEachTable(UUID tenant) {
    SliceEvent event = new SliceEvent(UUID.randomUUID(), tenant, Instant.EPOCH, "one line");
    TenantContext.run(
        tenant,
        () -> {
          events.add(List.of(event));
          transactions.executeWithoutResult(begun -> writeSharedRows(tenant));
        });
  }
}
