package dev.faultline.intake.application;

import dev.faultline.intake.domain.RawEvent;
import dev.faultline.intake.domain.RawEvent.Protocol;
import dev.faultline.intake.domain.RawText;
import dev.faultline.platform.Uuid7;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;

public class SyslogIntake {

  private final EventPublisher publisher;
  private final UUID tenantId;
  private final Clock clock;

  public SyslogIntake(EventPublisher publisher, UUID tenantId, Clock clock) {
    this.publisher = publisher;
    this.tenantId = tenantId;
    this.clock = clock;
  }

  public void receive(byte[] datagram, int length) {
    RawText.from(datagram, length).ifPresent(this::publish);
  }

  private void publish(RawText raw) {
    Instant now = clock.instant();
    publisher.publish(
        new RawEvent(
            Uuid7.at(now), tenantId, now, Protocol.SYSLOG_UDP, raw.text(), raw.truncated()));
  }
}
