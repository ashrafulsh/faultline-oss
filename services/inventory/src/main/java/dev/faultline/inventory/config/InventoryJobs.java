package dev.faultline.inventory.config;

import dev.faultline.inventory.application.Imports;
import dev.faultline.inventory.application.Resources;
import dev.faultline.inventory.application.Tombstones;
import dev.faultline.inventory.domain.Kind;
import dev.faultline.platform.tenancy.TenantContext;
import dev.faultline.platform.tenancy.TenantDirectory;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.util.EnumMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.dao.DataAccessException;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.stereotype.Component;
import org.springframework.transaction.TransactionException;

@Component
class InventoryJobs {

  private static final Logger LOG = LoggerFactory.getLogger(InventoryJobs.class);
  private static final int CHUNK = 500;
  private static final int OLD_IMPORTS = 20;
  private static final Duration BETWEEN_COUNTS = Duration.ofMinutes(1);
  private static final Duration BETWEEN_TOMBSTONES = Duration.ofHours(1);

  private final Tombstones tombstones;
  private final Resources resources;
  private final Imports imports;
  private final TenantDirectory tenants;
  private final TaskScheduler scheduler;
  private final Clock clock;
  private final Map<Kind, AtomicLong> counts = new EnumMap<>(Kind.class);

  InventoryJobs(
      Tombstones tombstones,
      Resources resources,
      Imports imports,
      TenantDirectory tenants,
      @Qualifier("messagingScheduler") TaskScheduler scheduler,
      MeterRegistry metrics,
      Clock clock) {
    this.tombstones = tombstones;
    this.resources = resources;
    this.imports = imports;
    this.tenants = tenants;
    this.scheduler = scheduler;
    this.clock = clock;
    for (Kind kind : Kind.values()) {
      AtomicLong count = new AtomicLong();
      counts.put(kind, count);
      Gauge.builder("faultline.inventory.resources", count, AtomicLong::get)
          .tag("kind", kind.name())
          .register(metrics);
    }
  }

  @EventListener(ApplicationReadyEvent.class)
  void begin() {
    scheduler.scheduleWithFixedDelay(this::count, BETWEEN_COUNTS);
    scheduler.scheduleWithFixedDelay(this::bury, BETWEEN_TOMBSTONES);
    scheduler.scheduleWithFixedDelay(this::forgetImports, BETWEEN_TOMBSTONES);
  }

  void bury() {
    tenants.all().forEach(tenant -> safely(tenant, this::buryAll));
  }

  private void buryAll() {
    int written;
    do {
      written = tombstones.write(clock.instant(), CHUNK);
    } while (written == CHUNK);
  }

  void forgetImports() {
    tenants.all().forEach(tenant -> safely(tenant, () -> imports.forget(OLD_IMPORTS)));
  }

  void count() {
    Map<Kind, Long> sums = new EnumMap<>(Kind.class);
    tenants
        .all()
        .forEach(
            tenant ->
                safely(
                    tenant,
                    () ->
                        resources
                            .count()
                            .forEach((kind, count) -> sums.merge(kind, count, Long::sum))));
    counts.forEach((kind, count) -> count.set(sums.getOrDefault(kind, 0L)));
  }

  private static void safely(UUID tenant, Runnable work) {
    try {
      TenantContext.run(tenant, work);
    } catch (DataAccessException | TransactionException notNow) {
      LOG.warn("a job of the inventory for {} waits: {}", tenant, notNow.toString());
    }
  }
}
