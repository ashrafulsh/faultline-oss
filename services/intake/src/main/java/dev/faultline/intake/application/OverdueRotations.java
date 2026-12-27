package dev.faultline.intake.application;

import dev.faultline.intake.application.RegistryStore.Overdue;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.TransactionException;

@Component
public class OverdueRotations {

  private static final Logger LOG = LoggerFactory.getLogger(OverdueRotations.class);

  private final RegistryStore store;
  private final Clock clock;
  private final AtomicInteger count;

  OverdueRotations(RegistryStore store, Clock clock, MeterRegistry metrics) {
    this.store = store;
    this.clock = clock;
    count = metrics.gauge("faultline.intake.rotations.overdue", new AtomicInteger());
  }

  @Scheduled(fixedDelay = 60, initialDelay = 1, timeUnit = TimeUnit.MINUTES)
  public void look() {
    try {
      List<Overdue> overdue = store.overdue(clock.instant());
      count.set(overdue.size());
      overdue.forEach(
          one ->
              LOG.warn(
                  "login {} of operator {} has two users for more than 14 days; {} sources were"
                      + " not seen with the new one: {}",
                  one.profile(),
                  one.tenant(),
                  one.sources(),
                  one.names()));
    } catch (DataAccessException | TransactionException notNow) {
      LOG.warn("logins that change for too long are looked for in an hour: {}", notNow.toString());
    }
  }
}
