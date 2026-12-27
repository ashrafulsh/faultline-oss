package dev.faultline.intake.domain;

import java.time.Instant;
import java.util.UUID;

public record EngineLogin(
    Sender sender,
    SourceChannel channel,
    UUID binding,
    EngineId engine,
    Instant ownedSince,
    EngineClock clock,
    Login login,
    LocalKeys keys) {

  public Trust trust() {
    return login.isLegacy() ? Trust.LOW : Trust.HIGH;
  }
}
