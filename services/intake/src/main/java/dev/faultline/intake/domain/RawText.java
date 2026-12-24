package dev.faultline.intake.domain;

import static java.nio.charset.StandardCharsets.UTF_8;

import java.util.Optional;

public record RawText(String text, boolean truncated) {

  public static final int MOST_BYTES = 8_192;

  private static final int LONGEST_CHARACTER = 4;
  private static final char NUL = '\u0000';
  private static final char REPLACEMENT = '\uFFFD';

  public static Optional<RawText> from(byte[] datagram, int length) {
    if (length == 0) {
      return Optional.empty();
    }
    boolean truncated = length > MOST_BYTES;
    int kept = truncated ? characterBorder(datagram) : length;
    String text = new String(datagram, 0, kept, UTF_8).replace(NUL, REPLACEMENT);
    return Optional.of(new RawText(text, truncated));
  }

  private static int characterBorder(byte[] datagram) {
    for (int border = MOST_BYTES; border > MOST_BYTES - LONGEST_CHARACTER; border--) {
      if (!continuesACharacter(datagram[border])) {
        return border;
      }
    }
    return MOST_BYTES;
  }

  private static boolean continuesACharacter(byte value) {
    return (value & 0b1100_0000) == 0b1000_0000;
  }
}
