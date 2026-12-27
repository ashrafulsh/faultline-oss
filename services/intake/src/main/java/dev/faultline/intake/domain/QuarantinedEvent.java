package dev.faultline.intake.domain;

import java.time.Instant;
import java.util.UUID;

public record QuarantinedEvent(
    UUID id,
    Instant receivedAt,
    String address,
    SourceChannel channel,
    String identity,
    Rejection reason,
    byte[] sample) {

  public static final int MOST_SAMPLE_BYTES = 2_048;
}
