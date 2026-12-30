package dev.faultline.intake.domain;

import java.time.Instant;

public record SocketLoss(Instant minute, Instant from, Instant to) {

  public SocketLoss plus(SocketLoss other) {
    return new SocketLoss(
        minute,
        from.isBefore(other.from) ? from : other.from,
        to.isAfter(other.to) ? to : other.to);
  }
}
