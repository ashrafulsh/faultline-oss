package dev.faultline.intake.application;

import dev.faultline.intake.application.EventPublisher.Receipt;
import dev.faultline.intake.domain.Folding;
import dev.faultline.intake.domain.Folding.Folded;
import dev.faultline.intake.domain.Sender;
import dev.faultline.intake.domain.Snmp;
import dev.faultline.intake.domain.SourceChannel;
import dev.faultline.intake.domain.SourceEvent;
import dev.faultline.intake.domain.SourceSeq;
import dev.faultline.intake.domain.Syslog;
import dev.faultline.intake.domain.Trust;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;
import org.springframework.context.SmartLifecycle;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
class Arrivals implements SmartLifecycle {

  private static final int BEFORE_THE_LISTENERS = DEFAULT_PHASE - 1;

  record Content(
      UUID messageId,
      @Nullable Instant sourceTime,
      SourceSeq sequence,
      boolean truncated,
      @Nullable Snmp snmp,
      @Nullable Syslog syslog,
      @Nullable Map<String, Object> ves) {

    boolean isHeartbeat() {
      return ves != null
          && ves.get("commonEventHeader") instanceof Map<?, ?> header
          && "heartbeat".equals(header.get("domain"));
    }
  }

  private final EventPublisher publisher;
  private final SeenUsers users;
  private final SourceTraffic traffic;
  private final SourceWatch watch;
  private final IntakeCounts counts;
  private final Accounts accounts;
  private final Clock clock;
  private final Map<UUID, Folding<Receipt>> perSource = new ConcurrentHashMap<>();
  private volatile boolean isRunning;

  Arrivals(
      EventPublisher publisher,
      SeenUsers users,
      SourceTraffic traffic,
      SourceWatch watch,
      IntakeCounts counts,
      Accounts accounts,
      Clock clock) {
    this.publisher = publisher;
    this.users = users;
    this.traffic = traffic;
    this.watch = watch;
    this.counts = counts;
    this.accounts = accounts;
    this.clock = clock;
  }

  Instant now() {
    return clock.instant().truncatedTo(ChronoUnit.MICROS);
  }

  void accept(
      Instant now,
      Sender sender,
      Trust trust,
      SourceChannel channel,
      Content content,
      Receipt receipt) {
    users.heard(sender);
    traffic.heard(sender.source());
    watch.heard(sender, now, content.isHeartbeat());
    counts.received(channel.name());
    accounts.received(sender, now);
    SourceEvent event =
        new SourceEvent(
            content.messageId(),
            sender.tenant(),
            sender.source(),
            sender.element(),
            trust,
            channel,
            now,
            content.sourceTime(),
            content.sequence(),
            1,
            now,
            content.truncated(),
            content.snmp(),
            content.syslog(),
            content.ves(),
            null);
    if (channel == SourceChannel.VES) {
      publisher.publish(event, receipt);
      return;
    }
    Folding<Receipt> folding = perSource.computeIfAbsent(sender.source(), first -> new Folding<>());
    synchronized (folding) {
      publish(folding.add(event, receipt));
    }
  }

  @Scheduled(fixedRate = 200, timeUnit = TimeUnit.MILLISECONDS)
  void publishOverdue() {
    Instant now = clock.instant();
    publishFrom(folding -> folding.overdue(now));
  }

  private void publishFrom(Function<Folding<Receipt>, List<Folded<Receipt>>> ready) {
    perSource
        .values()
        .forEach(
            folding -> {
              synchronized (folding) {
                publish(ready.apply(folding));
              }
            });
  }

  private void publish(List<Folded<Receipt>> ready) {
    ready.forEach(one -> publisher.publish(one.event(), Receipt.ofAll(one.parts())));
  }

  @Override
  public void start() {
    isRunning = true;
  }

  @Override
  public void stop() {
    publishFrom(Folding::rest);
    isRunning = false;
  }

  @Override
  public boolean isRunning() {
    return isRunning;
  }

  @Override
  public int getPhase() {
    return BEFORE_THE_LISTENERS;
  }
}
