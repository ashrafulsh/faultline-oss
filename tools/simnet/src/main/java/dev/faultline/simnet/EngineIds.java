package dev.faultline.simnet;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

final class EngineIds {

  private static final int ENTERPRISE_32473 = 0x80007ed9;
  private static final byte TEXT = 4;
  private static final int LONGEST_NAME = 27;

  private EngineIds() {}

  static byte[] of(String element) {
    byte[] name = element.getBytes(StandardCharsets.US_ASCII);
    if (name.length > LONGEST_NAME) {
      throw new IllegalArgumentException(element + " is too long for an engine ID");
    }
    return ByteBuffer.allocate(5 + name.length)
        .putInt(ENTERPRISE_32473)
        .put(TEXT)
        .put(name)
        .array();
  }
}
