package dev.faultline.intake.domain;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.UUID;
import java.util.zip.CRC32;

public record EngineOwner(
    EngineId engine, UUID tenant, UUID source, Instant createdAt, Instant firstAuthenticatedAt) {

  private static final int LARGEST_TAG = 1_000_000_000;

  public int tag() {
    CRC32 sum = new CRC32();
    sum.update((source + " " + createdAt).getBytes(StandardCharsets.US_ASCII));
    return (int) (sum.getValue() % LARGEST_TAG);
  }
}
