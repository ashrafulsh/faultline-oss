package dev.faultline.intake.application;

import dev.faultline.intake.application.ClockStore.Heard;
import dev.faultline.intake.domain.EngineId;
import dev.faultline.intake.domain.EngineLogin;
import dev.faultline.intake.domain.Sender;
import dev.faultline.platform.tenancy.TenantContext;
import jakarta.annotation.PreDestroy;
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
public class EngineClocks {

  private static final Logger LOG = LoggerFactory.getLogger(EngineClocks.class);

  private final DeviceClocks live;
  private final ClockStore store;
  private final Sources sources;
  private final SourceTraffic traffic;
  private final Map<EngineId, Sender> heard = new ConcurrentHashMap<>();

  EngineClocks(DeviceClocks live, ClockStore store, Sources sources, SourceTraffic traffic) {
    this.live = live;
    this.store = store;
    this.sources = sources;
    this.traffic = traffic;
  }

  public void heard(EngineLogin login) {
    heard.put(login.engine(), login.sender());
  }

  public synchronized void reset(UUID source) {
    EngineId engine = sources.resetEngineTime(source);
    heard.remove(engine);
    live.forget(engine);
    traffic.forgetRejections(source);
  }

  @PreDestroy
  @Scheduled(fixedDelay = 10, timeUnit = TimeUnit.SECONDS)
  synchronized void keep() {
    Map<UUID, Map<EngineId, Heard>> perTenant = new HashMap<>();
    Map<EngineId, Sender> taken = new HashMap<>(heard);
    taken.forEach(
        (engine, sender) -> {
          heard.remove(engine, sender);
          live.of(engine)
              .ifPresent(
                  clock ->
                      perTenant
                          .computeIfAbsent(sender.tenant(), tenant -> new HashMap<>())
                          .put(engine, new Heard(sender.source(), clock)));
        });
    perTenant.forEach(
        (tenant, clocks) -> {
          try {
            TenantContext.run(tenant, () -> store.keep(tenant, clocks));
          } catch (DataAccessException | TransactionException notNow) {
            clocks.keySet().forEach(engine -> heard.putIfAbsent(engine, taken.get(engine)));
            LOG.warn(
                "the clocks of {} devices of operator {} are not stored yet: {}",
                clocks.size(),
                tenant,
                notNow.toString());
          }
        });
  }
}
