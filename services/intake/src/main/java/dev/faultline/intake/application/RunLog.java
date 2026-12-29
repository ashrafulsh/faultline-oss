package dev.faultline.intake.application;

import jakarta.annotation.PreDestroy;
import java.time.Clock;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.event.ContextRefreshedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.TransactionException;

@Component
class RunLog {

  private static final Logger LOG = LoggerFactory.getLogger(RunLog.class);

  private final RunStore store;
  private final Accounts accounts;
  private final Clock clock;
  private final String instance;
  private final Instant started;
  private boolean isBegun;

  RunLog(
      RunStore store,
      Accounts accounts,
      Clock clock,
      @Value("${faultline.snmp.instance}") String instance) {
    this.store = store;
    this.accounts = accounts;
    this.clock = clock;
    this.instance = instance;
    started = clock.instant();
  }

  @EventListener(ContextRefreshedEvent.class)
  void begin() {
    if (!isBegun) {
      store.begin(accounts.run(), instance, started, clock.instant());
      isBegun = true;
    }
  }

  @PreDestroy
  void close() {
    if (!isBegun || !accounts.flush()) {
      return;
    }
    try {
      store.close(accounts.run(), clock.instant());
    } catch (DataAccessException | TransactionException away) {
      LOG.warn("this run is not marked as closed: {}", away.toString());
    }
  }
}
