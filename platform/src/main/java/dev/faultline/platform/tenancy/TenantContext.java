package dev.faultline.platform.tenancy;

import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.transaction.support.TransactionSynchronizationManager;

public final class TenantContext {

  private static final ScopedValue<UUID> TENANT = ScopedValue.newInstance();

  private TenantContext() {}

  public static <T, X extends Throwable> T call(
      UUID tenant, ScopedValue.CallableOp<? extends T, X> work) throws X {
    return scope(tenant).call(work);
  }

  public static void run(UUID tenant, Runnable work) {
    scope(tenant).run(work);
  }

  static <T> T inTransaction(UUID tenant, Supplier<T> work) {
    return ScopedValue.where(TENANT, tenant).call(work::get);
  }

  private static ScopedValue.Carrier scope(UUID tenant) {
    if (TransactionSynchronizationManager.isActualTransactionActive()) {
      throw new IllegalStateException("a transaction keeps the tenant it began with");
    }
    return ScopedValue.where(TENANT, Objects.requireNonNull(tenant));
  }

  public static Optional<UUID> current() {
    return TENANT.isBound() ? Optional.of(TENANT.get()) : Optional.empty();
  }
}
