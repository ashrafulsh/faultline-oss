package dev.faultline.fixture.domain;

import java.time.Clock;
import java.time.Instant;

public record CleanDomain(long occurrences) {

  public Instant at(Clock clock) {
    return Instant.now(clock);
  }
}
