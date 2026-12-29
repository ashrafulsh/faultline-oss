package dev.faultline.intake.domain;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

public record SourceEvent(
    UUID messageId,
    UUID tenantId,
    UUID sourceId,
    UUID elementId,
    Trust trust,
    SourceChannel channel,
    Instant receivedAt,
    Instant sourceTime,
    SourceSeq sourceSeq,
    int repeatCount,
    Instant firstReceivedAt,
    boolean truncated,
    Snmp snmp,
    Syslog syslog,
    Map<String, Object> ves,
    Internal internal) {

  SourceEvent repeated(int count, Instant since) {
    return new SourceEvent(
        messageId,
        tenantId,
        sourceId,
        elementId,
        trust,
        channel,
        receivedAt,
        sourceTime,
        sourceSeq,
        count,
        since,
        truncated,
        snmp,
        syslog,
        ves,
        internal);
  }
}
