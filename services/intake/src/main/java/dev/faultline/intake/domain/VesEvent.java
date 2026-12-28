package dev.faultline.intake.domain;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.UUID;

public record VesEvent(String id, long sequence, Instant time, Map<String, Object> content) {

  private static final long WITHOUT_VERSION = ~0xF000L;
  private static final long VERSION = 8L << 12;
  private static final long WITHOUT_VARIANT = ~(0b11L << 62);
  private static final long RFC_VARIANT = 0b10L << 62;

  public UUID idFrom(UUID source) {
    long micros = ChronoUnit.MICROS.between(Instant.EPOCH, time);
    ByteBuffer hash = ByteBuffer.wrap(hash(source, sequence + "/" + micros + "/" + id));
    return new UUID(
        hash.getLong() & WITHOUT_VERSION | VERSION, hash.getLong() & WITHOUT_VARIANT | RFC_VARIANT);
  }

  private static byte[] hash(UUID space, String name) {
    try {
      MessageDigest digest = MessageDigest.getInstance("SHA-256");
      digest.update(
          ByteBuffer.allocate(2 * Long.BYTES)
              .putLong(space.getMostSignificantBits())
              .putLong(space.getLeastSignificantBits())
              .flip());
      return digest.digest(name.getBytes(StandardCharsets.UTF_8));
    } catch (NoSuchAlgorithmException impossible) {
      throw new IllegalStateException(impossible);
    }
  }
}
