package dev.faultline.intake.domain;

import java.time.Instant;
import java.util.UUID;

public record RawEvent(
    UUID messageId,
    UUID tenantId,
    Instant receivedAt,
    Protocol protocol,
    String rawText,
    boolean truncated) {

  public enum Protocol {
    SYSLOG_UDP
  }
}
