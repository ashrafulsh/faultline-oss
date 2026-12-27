package dev.faultline.intake.domain;

import java.time.Duration;
import java.time.Instant;

public record EngineClock(int boots, int seconds, int latest, Instant seenAt) {

  public EngineClock at(Instant now) {
    long passed = Math.max(0, Duration.between(seenAt, now).toSeconds());
    return new EngineClock(boots, (int) Math.min(Integer.MAX_VALUE, seconds + passed), latest, now);
  }
}
