package dev.faultline.intake.application;

import dev.faultline.intake.application.EventPublisher.Receipt;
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
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;

@Component
class Arrivals {

  record Content(
      UUID messageId,
      @Nullable Instant sourceTime,
      SourceSeq sequence,
      boolean truncated,
      @Nullable Snmp snmp,
      @Nullable Syslog syslog,
      @Nullable Map<String, Object> ves) {}

  private final EventPublisher publisher;
  private final SeenUsers users;
  private final SourceTraffic traffic;
  private final IntakeCounts counts;
  private final Clock clock;

  Arrivals(
      EventPublisher publisher,
      SeenUsers users,
      SourceTraffic traffic,
      IntakeCounts counts,
      Clock clock) {
    this.publisher = publisher;
    this.users = users;
    this.traffic = traffic;
    this.counts = counts;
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
    counts.received(channel.name());
    publisher.publish(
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
            content.ves()),
        receipt);
  }
}
