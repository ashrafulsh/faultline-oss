package dev.faultline.intake.application;

import dev.faultline.intake.domain.AccountMinute;
import dev.faultline.intake.domain.Sender;
import dev.faultline.intake.domain.SourceEvent;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PreDestroy;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.TransactionException;

@Component
public class Accounts {

  static final Duration SETTLED = Duration.ofMinutes(5);

  private static final Logger LOG = LoggerFactory.getLogger(Accounts.class);
  private static final Duration KEPT = Duration.ofDays(35);
  private static final Duration SHOWN = Duration.ofDays(1);
  private static final UUID NOBODY = new UUID(0, 0);

  private record Key(UUID source, Instant minute) {}

  private final AccountStore store;
  private final Clock clock;
  private final Map<Instant, Long> open = new HashMap<>();
  private Map<Key, AccountMinute> unwritten = new HashMap<>();

  Accounts(AccountStore store, MeterRegistry metrics, Clock clock) {
    this.store = store;
    this.clock = clock;
    metrics.gauge("faultline.intake.accounting.imbalance", this, Accounts::imbalance);
  }

  void received(Sender sender, Instant at) {
    count(new AccountMinute(sender.tenant(), sender.source(), minute(at), 1, 0, 0, 0, 0, 0));
  }

  void rejected(@Nullable Sender sender) {
    UUID tenant = sender == null ? NOBODY : sender.tenant();
    UUID source = sender == null ? NOBODY : sender.source();
    count(new AccountMinute(tenant, source, minute(clock.instant()), 1, 0, 0, 0, 1, 0));
  }

  public void published(SourceEvent event) {
    ended(event, 1, event.repeatCount() - 1L, 0);
  }

  public void dropped(SourceEvent event) {
    ended(event, 0, 0, event.repeatCount());
  }

  private void ended(SourceEvent event, long published, long folded, long dropped) {
    count(
        new AccountMinute(
            event.tenantId(),
            event.sourceId(),
            minute(event.receivedAt()),
            0,
            published,
            folded,
            0,
            0,
            dropped));
  }

  private synchronized void count(AccountMinute more) {
    unwritten.merge(new Key(more.source(), more.minute()), more, AccountMinute::plus);
    open.merge(more.minute(), more.open(), Long::sum);
  }

  @PreDestroy
  @Scheduled(fixedDelay = 10, initialDelay = 10, timeUnit = TimeUnit.SECONDS)
  public void flush() {
    Collection<AccountMinute> minutes = taken();
    if (minutes.isEmpty()) {
      return;
    }
    try {
      store.add(minutes);
    } catch (DataAccessException | TransactionException away) {
      giveBack(minutes);
      LOG.warn("the counts of {} sources are not stored yet: {}", minutes.size(), away.toString());
    }
  }

  private synchronized Collection<AccountMinute> taken() {
    Collection<AccountMinute> all = List.copyOf(unwritten.values());
    unwritten = new HashMap<>();
    return all;
  }

  private synchronized void giveBack(Collection<AccountMinute> minutes) {
    minutes.forEach(
        one -> unwritten.merge(new Key(one.source(), one.minute()), one, AccountMinute::plus));
  }

  @Scheduled(fixedDelay = 1, timeUnit = TimeUnit.HOURS)
  void removeOld() {
    try {
      store.removeBefore(clock.instant().minus(KEPT));
    } catch (DataAccessException | TransactionException away) {
      LOG.warn("old counts stay for another hour: {}", away.toString());
    }
  }

  synchronized long imbalance() {
    Instant now = clock.instant();
    Instant settled = now.minus(SETTLED);
    open.entrySet()
        .removeIf(
            one ->
                one.getKey().isBefore(now.minus(SHOWN))
                    || one.getValue() == 0 && one.getKey().isBefore(settled));
    return open.entrySet().stream()
        .filter(one -> one.getKey().isBefore(settled))
        .mapToLong(one -> Math.abs(one.getValue()))
        .sum();
  }

  private static Instant minute(Instant at) {
    return at.truncatedTo(ChronoUnit.MINUTES);
  }
}
