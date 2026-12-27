package dev.faultline.intake.domain;

import java.time.Instant;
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
    Syslog syslog) {}
