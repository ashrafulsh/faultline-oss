package dev.faultline.intake.application;

import dev.faultline.intake.application.SourceStateStore.Change;
import dev.faultline.intake.application.SourceStateStore.Heard;
import dev.faultline.intake.domain.Sender;
import dev.faultline.platform.tenancy.TenantContext;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.TransactionException;

@Component
class SourceWatch {

  static final int AT_ONCE = 1_000;

  private static final Logger LOG = LoggerFactory.getLogger(SourceWatch.class);

  private final SourceStateStore store;
  private final SourceStates states;
  private final Clock clock;
  private final Instant listeningSince;
  private final Map<UUID, Heard> heard = new ConcurrentHashMap<>();

  SourceWatch(SourceStateStore store, SourceStates states, Clock clock) {
    this.store = store;
    this.states = states;
    this.clock = clock;
    listeningSince = clock.instant();
  }

  void heard(Sender sender, Instant at, boolean isHeartbeat) {
    keep(new Heard(sender.source(), sender.tenant(), at, isHeartbeat));
  }

  private void keep(Heard one) {
    heard.merge(
        one.source(),
        one,
        (known, more) ->
            new Heard(
                more.source(),
                more.tenant(),
                known.at().isAfter(more.at()) ? known.at() : more.at(),
                known.hasHeartbeat() || more.hasHeartbeat()));
  }

  @Scheduled(fixedDelay = 5, initialDelay = 5, timeUnit = TimeUnit.SECONDS)
  void look() {
    List<Heard> latest =
        List.copyOf(heard.keySet()).stream().map(heard::remove).filter(Objects::nonNull).toList();
    try {
      if (!latest.isEmpty()) {
        store.heard(latest);
      }
    } catch (DataAccessException | TransactionException away) {
      latest.forEach(this::keep);
      LOG.warn("the state of the sources is looked at later: {}", away.toString());
      return;
    }
    change();
  }

  private void change() {
    Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
    try {
      store.due(now, listeningSince, AT_ONCE).stream()
          .collect(Collectors.groupingBy(Change::tenant))
          .forEach((tenant, changes) -> change(tenant, changes, now));
    } catch (DataAccessException | TransactionException away) {
      LOG.warn("the state of the sources is looked at later: {}", away.toString());
    }
  }

  private void change(UUID tenant, List<Change> changes, Instant now) {
    try {
      TenantContext.run(tenant, () -> states.change(changes, now));
    } catch (DataAccessException | TransactionException away) {
      LOG.warn("the state of {} sources is told later: {}", changes.size(), away.toString());
    }
  }
}
