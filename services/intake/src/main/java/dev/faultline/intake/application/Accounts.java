package dev.faultline.intake.application;

import dev.faultline.intake.application.AccountStore.Entry;
import dev.faultline.intake.domain.AccountMinute;
import dev.faultline.intake.domain.Damaged;
import dev.faultline.intake.domain.Loss;
import dev.faultline.intake.domain.Sender;
import dev.faultline.intake.domain.SocketLoss;
import dev.faultline.intake.domain.SourceEvent;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PreDestroy;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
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
  private static final Duration MARGIN = Duration.ofSeconds(1);
  private static final Duration SHOWN = Duration.ofDays(1);
  private static final UUID NOBODY = new UUID(0, 0);
  private static final UUID SOCKET = new UUID(0, 1);

  private record Key(UUID source, Instant minute) {}

  private record LossKey(UUID source, Instant minute, Loss.Reason reason) {}

  private record Unwritten(
      Map<Key, AccountMinute> minutes,
      Map<LossKey, Loss> losses,
      Map<Instant, SocketLoss> socketLosses,
      Map<String, SpoolPosition> positions) {

    private Unwritten() {
      this(new HashMap<>(), new HashMap<>(), new HashMap<>(), new HashMap<>());
    }

    private void add(SocketLoss more) {
      socketLosses.merge(more.minute(), more, SocketLoss::plus);
    }

    private void add(AccountMinute more) {
      minutes.merge(new Key(more.source(), more.minute()), more, AccountMinute::plus);
    }

    private void add(Loss more) {
      losses.merge(new LossKey(more.source(), more.minute(), more.reason()), more, Loss::plus);
    }
  }

  private final AccountStore store;
  private final Clock clock;
  private final Map<Instant, Long> open = new HashMap<>();
  private final SocketQueues queues;
  private final Object flushing = new Object();
  private final UUID run = UUID.randomUUID();
  private final TreeMap<Instant, Integer> onTheirWay = new TreeMap<>();
  private Unwritten unwritten = new Unwritten();
  private final Map<String, SpoolPosition> storedPositions = new ConcurrentHashMap<>();

  Accounts(AccountStore store, SocketQueues queues, MeterRegistry metrics, Clock clock) {
    this.store = store;
    this.queues = queues;
    this.clock = clock;
    metrics.gauge("faultline.intake.accounting.imbalance", this, Accounts::imbalance);
  }

  synchronized void received(Sender sender, Instant at) {
    count(new AccountMinute(sender.tenant(), sender.source(), minute(at), 1, 0, 0, 0, 0, 0));
    onTheirWay.merge(second(at), 1, Integer::sum);
  }

  synchronized void rejected(@Nullable Sender sender) {
    UUID tenant = sender == null ? NOBODY : sender.tenant();
    UUID source = sender == null ? NOBODY : sender.source();
    count(new AccountMinute(tenant, source, minute(clock.instant()), 1, 0, 0, 0, 1, 0));
  }

  public synchronized void published(SourceEvent event) {
    count(event, 1, event.repeatCount() - 1L, 0, 0);
    ended(event);
  }

  public synchronized void spooled(SourceEvent event) {
    count(event, 0, event.repeatCount() - 1L, 1, 0);
    ended(event);
  }

  public synchronized void dropped(SourceEvent event, Loss.Reason reason) {
    count(event, 0, 0, 0, event.repeatCount());
    lose(event, reason);
    ended(event);
  }

  private void lose(SourceEvent event, Loss.Reason reason) {
    unwritten.add(
        new Loss(
            event.tenantId(),
            event.sourceId(),
            event.elementId(),
            minute(event.receivedAt()),
            reason,
            event.firstReceivedAt(),
            event.receivedAt(),
            event.repeatCount()));
  }

  public synchronized void replayed(Replayed done) {
    done.published().forEach(event -> count(event, 1, 0, -1, 0));
    for (SourceEvent event : done.refused()) {
      count(event, 0, 1L - event.repeatCount(), -1, event.repeatCount());
      lose(event, Loss.Reason.REFUSED_BY_KAFKA);
    }
    for (Damaged one : done.damaged()) {
      Instant at = one.at() == null ? clock.instant() : one.at();
      count(new AccountMinute(one.tenant(), one.source(), minute(at), 0, 0, 0, -1, 0, 1));
      unwritten.add(
          new Loss(
              one.tenant(), one.source(), null, minute(at), Loss.Reason.SPOOL_CORRUPT, at, at, 1));
    }
    unwritten.positions().put(done.lane(), done.position());
  }

  synchronized void droppedByTheSocket(long number, Instant from, Instant to) {
    count(new AccountMinute(NOBODY, SOCKET, minute(to), number, 0, 0, 0, 0, number));
    unwritten.add(
        new Loss(NOBODY, SOCKET, null, minute(to), Loss.Reason.SOCKET_DROP, from, to, number));
    unwritten.add(new SocketLoss(minute(to), from, to));
  }

  public @Nullable SpoolPosition storedPosition(String lane) {
    return storedPositions.get(lane);
  }

  UUID run() {
    return run;
  }

  private void count(SourceEvent event, long published, long folded, long spooled, long dropped) {
    count(
        new AccountMinute(
            event.tenantId(),
            event.sourceId(),
            minute(event.receivedAt()),
            0,
            published,
            folded,
            spooled,
            0,
            dropped));
  }

  private void count(AccountMinute more) {
    unwritten.add(more);
    open.merge(more.minute(), more.open(), Long::sum);
  }

  private void ended(SourceEvent event) {
    onTheirWay.computeIfPresent(
        second(event.receivedAt()),
        (second, before) -> before > event.repeatCount() ? before - event.repeatCount() : null);
  }

  @PreDestroy
  @Scheduled(fixedDelay = 10, initialDelay = 10, timeUnit = TimeUnit.SECONDS)
  public boolean flush() {
    synchronized (flushing) {
      Unwritten taken;
      Entry entry;
      synchronized (this) {
        taken = unwritten;
        unwritten = new Unwritten();
        entry =
            new Entry(
                run,
                clock.instant(),
                safeUntil(),
                List.copyOf(taken.minutes().values()),
                List.copyOf(taken.losses().values()),
                Map.copyOf(taken.positions()),
                List.copyOf(taken.socketLosses().values()));
      }
      try {
        store.add(entry);
        storedPositions.putAll(taken.positions());
        return true;
      } catch (DataAccessException | TransactionException away) {
        giveBack(taken);
        LOG.warn(
            "the counts of {} sources are not stored yet: {}",
            entry.minutes().size(),
            away.toString());
        return false;
      }
    }
  }

  private Instant safeUntil() {
    Instant now = clock.instant();
    Instant oldest = onTheirWay.isEmpty() ? now : onTheirWay.firstKey();
    Instant emptyAt = queues.emptyAt();
    Instant safe = emptyAt.isBefore(oldest) ? emptyAt : oldest;
    return (safe.isBefore(now) ? safe : now).minus(MARGIN);
  }

  private synchronized void giveBack(Unwritten taken) {
    taken.minutes().values().forEach(unwritten::add);
    taken.losses().values().forEach(unwritten::add);
    taken.socketLosses().values().forEach(unwritten::add);
    taken.positions().forEach(unwritten.positions()::putIfAbsent);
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

  private static Instant second(Instant at) {
    return at.truncatedTo(ChronoUnit.SECONDS);
  }

  private static Instant minute(Instant at) {
    return at.truncatedTo(ChronoUnit.MINUTES);
  }
}
