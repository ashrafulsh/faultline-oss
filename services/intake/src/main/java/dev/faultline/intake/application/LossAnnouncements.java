package dev.faultline.intake.application;

import dev.faultline.intake.application.LossNews.Unannounced;
import dev.faultline.intake.domain.Internal;
import dev.faultline.intake.domain.SourceChannel;
import dev.faultline.intake.domain.SourceEvent;
import dev.faultline.intake.domain.SourceSeq;
import dev.faultline.intake.domain.Trust;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.TransactionException;

@Component
class LossAnnouncements {

  static final Duration MINUTE_AND_ITS_LAST_FLUSH = Duration.ofSeconds(75);
  static final int AT_ONCE = 500;

  private static final Logger LOG = LoggerFactory.getLogger(LossAnnouncements.class);

  private final LossNews news;
  private final Announcer announcer;
  private final Clock clock;

  LossAnnouncements(LossNews news, Announcer announcer, Clock clock) {
    this.news = news;
    this.announcer = announcer;
    this.clock = clock;
  }

  @Scheduled(fixedDelay = 10, initialDelay = 10, timeUnit = TimeUnit.SECONDS)
  void announce() {
    try {
      List<Unannounced> due =
          news.unannounced(clock.instant().minus(MINUTE_AND_ITS_LAST_FLUSH), AT_ONCE);
      if (due.isEmpty()) {
        return;
      }
      Set<UUID> stored =
          announcer.announce(due.stream().map(LossAnnouncements::event).toList()).stream()
              .map(SourceEvent::messageId)
              .collect(Collectors.toSet());
      news.announced(due.stream().filter(one -> stored.contains(one.id())).toList());
      if (stored.size() < due.size()) {
        LOG.warn("{} losses are not announced yet", due.size() - stored.size());
      }
    } catch (DataAccessException | TransactionException away) {
      LOG.warn("losses are announced later: {}", away.toString());
    }
  }

  private static SourceEvent event(Unannounced one) {
    return new SourceEvent(
        one.id(),
        one.loss().tenant(),
        one.loss().source(),
        one.loss().element(),
        Trust.HIGH,
        SourceChannel.INTERNAL,
        one.changedAt(),
        null,
        new SourceSeq(null, null, null, null),
        1,
        one.changedAt(),
        false,
        null,
        null,
        null,
        Internal.loss(one.loss()));
  }
}
