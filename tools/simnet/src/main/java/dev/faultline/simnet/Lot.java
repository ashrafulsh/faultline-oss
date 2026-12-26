package dev.faultline.simnet;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

record Lot(String owner) {

  long below(String question, long limit) {
    byte[] drawn =
        Digests.sha256().digest((owner + ' ' + question).getBytes(StandardCharsets.UTF_8));
    return Math.floorMod(ByteBuffer.wrap(drawn).getLong(), limit);
  }
}
