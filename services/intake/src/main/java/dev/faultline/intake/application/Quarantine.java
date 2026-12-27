package dev.faultline.intake.application;

import dev.faultline.intake.application.QuarantineShelf.Place;
import dev.faultline.intake.domain.QuarantinedEvent;
import dev.faultline.intake.domain.Rejection;
import dev.faultline.intake.domain.SourceChannel;
import dev.faultline.platform.Uuid7;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.TransactionException;

@Component
public class Quarantine {

  static final int MOST_OF_AN_ADDRESS = 10;
  static final int MOST_OF_ALL = 1_000;
  static final int LONGEST_IDENTITY = 200;

  private static final Logger LOG = LoggerFactory.getLogger(Quarantine.class);
  private static final Duration WINDOW = Duration.ofMinutes(1);
  private static final Duration KEPT = Duration.ofDays(30);

  private final QuarantineStore store;
  private final QuarantineShelf shelf;
  private final Clock clock;
  private final Map<String, Integer> perAddress = new HashMap<>();
  private List<QuarantinedEvent> waiting = new ArrayList<>();
  private Instant windowEnds = Instant.MIN;
  private int inWindow;

  Quarantine(QuarantineStore store, QuarantineShelf shelf, Clock clock) {
    this.store = store;
    this.shelf = shelf;
    this.clock = clock;
  }

  public List<QuarantinedEvent> newest(Place before, int most) {
    return shelf.newest(before, most);
  }

  synchronized void put(
      String address,
      SourceChannel channel,
      String identity,
      Rejection reason,
      byte @Nullable [] sample) {
    Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
    if (!now.isBefore(windowEnds)) {
      windowEnds = now.plus(WINDOW);
      inWindow = 0;
      perAddress.clear();
    }
    if (inWindow == MOST_OF_ALL || perAddress.getOrDefault(address, 0) == MOST_OF_AN_ADDRESS) {
      return;
    }
    inWindow++;
    perAddress.merge(address, 1, Integer::sum);
    waiting.add(
        new QuarantinedEvent(
            Uuid7.at(now),
            now,
            address,
            channel,
            identity.substring(0, Math.min(identity.length(), LONGEST_IDENTITY)),
            reason,
            sample));
  }

  private synchronized List<QuarantinedEvent> taken() {
    List<QuarantinedEvent> all = waiting;
    waiting = new ArrayList<>();
    return all;
  }

  @Scheduled(fixedDelay = 1, timeUnit = TimeUnit.SECONDS)
  void store() {
    List<QuarantinedEvent> events = taken();
    if (events.isEmpty()) {
      return;
    }
    try {
      store.add(events);
    } catch (DataAccessException | TransactionException away) {
      LOG.warn("{} unknown senders were not written down: {}", events.size(), away.toString());
    }
  }

  @Scheduled(fixedDelay = 1, timeUnit = TimeUnit.HOURS)
  void removeOld() {
    try {
      shelf.removeBefore(clock.instant().minus(KEPT));
    } catch (DataAccessException | TransactionException away) {
      LOG.warn("old unknown senders stay for another hour: {}", away.toString());
    }
  }
}
