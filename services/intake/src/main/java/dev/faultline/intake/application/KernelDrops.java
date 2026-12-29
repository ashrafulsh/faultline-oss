package dev.faultline.intake.application;

import java.time.Clock;
import java.time.Instant;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
class KernelDrops {

  private static final Logger LOG = LoggerFactory.getLogger(KernelDrops.class);

  private final SocketQueues queues;
  private final Accounts accounts;
  private final IntakeCounts counts;
  private final Clock clock;
  private Instant lookedAt;
  private long before;

  KernelDrops(SocketQueues queues, Accounts accounts, IntakeCounts counts, Clock clock) {
    this.queues = queues;
    this.accounts = accounts;
    this.counts = counts;
    this.clock = clock;
    lookedAt = clock.instant();
  }

  @Scheduled(fixedDelay = 1, timeUnit = TimeUnit.SECONDS)
  void look() {
    long all = queues.drops();
    Instant now = clock.instant();
    if (all > before) {
      accounts.droppedByTheSocket(all - before, lookedAt, now);
      counts.droppedByTheSocket(all - before);
      LOG.warn("the system dropped {} messages before they could be read", all - before);
    }
    before = all;
    lookedAt = now;
  }
}
