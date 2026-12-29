package dev.faultline.intake.domain;

import java.time.Instant;

public record Internal(
    String type, String severity, Loss.Reason reason, long count, Instant from, Instant to) {

  public static final String LOSS = "faultline.intake.loss";

  public static Internal loss(Loss loss) {
    return new Internal(LOSS, "CRITICAL", loss.reason(), loss.count(), loss.from(), loss.to());
  }
}
