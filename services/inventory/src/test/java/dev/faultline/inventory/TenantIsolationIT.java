package dev.faultline.inventory;

import dev.faultline.platform.tenancy.TenantContext;
import dev.faultline.platformtest.TenantIsolation;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.transaction.support.TransactionOperations;

@ContextConfiguration(initializers = InventoryServices.class)
class TenantIsolationIT extends TenantIsolation {

  @Autowired private JdbcClient database;
  @Autowired private TransactionOperations transactions;

  @Override
  protected void writeOneRowIntoEachTable(UUID tenant) {
    TenantContext.run(
        tenant, () -> transactions.executeWithoutResult(begun -> writeSharedRows(tenant)));
  }
}
