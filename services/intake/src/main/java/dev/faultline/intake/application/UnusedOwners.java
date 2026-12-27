package dev.faultline.intake.application;

import dev.faultline.platform.tenancy.TenantContext;
import dev.faultline.platform.tenancy.TenantDirectory;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.TransactionException;

@Component
class UnusedOwners {

  private static final Logger LOG = LoggerFactory.getLogger(UnusedOwners.class);

  private final Sources sources;
  private final TenantDirectory tenants;

  UnusedOwners(Sources sources, TenantDirectory tenants) {
    this.sources = sources;
    this.tenants = tenants;
  }

  @Scheduled(fixedDelay = 60, initialDelay = 1, timeUnit = TimeUnit.MINUTES)
  void release() {
    tenants.all().forEach(this::release);
  }

  private void release(UUID tenant) {
    try {
      int released = TenantContext.call(tenant, sources::releaseUnused);
      if (released > 0) {
        LOG.info("{} engine IDs of operator {} are free again", released, tenant);
      }
    } catch (DataAccessException | TransactionException notNow) {
      LOG.warn("unused engine IDs of {} stay for another hour: {}", tenant, notNow.toString());
    }
  }
}
