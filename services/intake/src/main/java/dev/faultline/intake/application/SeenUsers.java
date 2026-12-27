package dev.faultline.intake.application;

import dev.faultline.intake.domain.EngineLogin;
import dev.faultline.platform.tenancy.TenantContext;
import jakarta.annotation.PreDestroy;
import java.time.Clock;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.TransactionException;

@Component
public class SeenUsers {

  private static final Logger LOG = LoggerFactory.getLogger(SeenUsers.class);

  private record Seen(UUID tenant, Instant at) {}

  private final SourceStore store;
  private final Clock clock;
  private final Map<UUID, Seen> seen = new ConcurrentHashMap<>();

  SeenUsers(SourceStore store, Clock clock) {
    this.store = store;
    this.clock = clock;
  }

  void heard(EngineLogin login) {
    seen.put(login.binding(), new Seen(login.sender().tenant(), clock.instant()));
  }

  @PreDestroy
  @Scheduled(fixedDelay = 10, timeUnit = TimeUnit.SECONDS)
  public synchronized void keep() {
    Map<UUID, Map<UUID, Instant>> perTenant = new HashMap<>();
    new HashMap<>(seen)
        .forEach(
            (binding, last) -> {
              seen.remove(binding, last);
              perTenant
                  .computeIfAbsent(last.tenant(), tenant -> new HashMap<>())
                  .put(binding, last.at());
            });
    perTenant.forEach(
        (tenant, moments) -> {
          try {
            TenantContext.run(tenant, () -> store.seen(moments));
          } catch (DataAccessException | TransactionException notNow) {
            moments.forEach((binding, at) -> seen.putIfAbsent(binding, new Seen(tenant, at)));
            LOG.warn(
                "when {} users of operator {} were seen is not stored yet: {}",
                moments.size(),
                tenant,
                notNow.toString());
          }
        });
  }
}
