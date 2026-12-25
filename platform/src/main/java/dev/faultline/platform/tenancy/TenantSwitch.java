package dev.faultline.platform.tenancy;

import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionSynchronizationManager;

public final class TenantSwitch {

  private final JdbcClient database;

  TenantSwitch(JdbcClient database) {
    this.database = database;
  }

  public <T> T call(UUID tenant, Supplier<T> work) {
    if (!TransactionSynchronizationManager.isActualTransactionActive()) {
      throw new IllegalStateException("only a part of a transaction acts for another tenant");
    }
    String before = TenantContext.current().map(UUID::toString).orElse("");
    actFor(tenant.toString());
    T result;
    try {
      result = TenantContext.inTransaction(tenant, work);
    } catch (RuntimeException failure) {
      try {
        actFor(before);
      } catch (RuntimeException broken) {
        failure.addSuppressed(broken);
      }
      throw failure;
    }
    actFor(before);
    return result;
  }

  private void actFor(String tenant) {
    database
        .sql("select set_config('app.tenant_id', ?, true)")
        .param(tenant)
        .query(String.class)
        .single();
  }
}
