package dev.faultline.intake.domain;

import java.io.BufferedInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.util.regex.Pattern;

public final class SyslogFrames {

  public static final class BadFrame extends IOException {

    BadFrame(String message) {
      super(message);
    }
  }

  private static final int END = -1;
  private static final Pattern LENGTH = Pattern.compile("[1-9][0-9]{0,3}");

  private final InputStream in;
  private int first = END;

  public SyslogFrames(InputStream in) {
    this.in = new BufferedInputStream(in);
  }

  public boolean hasNext() throws IOException {
    first = in.read();
    return first != END;
  }

  public byte[] next() throws IOException {
    int length = length();
    byte[] frame = in.readNBytes(length);
    if (frame.length < length) {
      throw new EOFException();
    }
    return frame;
  }

  private int length() throws IOException {
    StringBuilder digits = new StringBuilder();
    for (int sign = first; digits.isEmpty() || sign != ' '; sign = in.read()) {
      if (sign == END) {
        throw new EOFException();
      }
      if (!LENGTH.matcher(digits.append((char) sign)).matches()) {
        throw badLength();
      }
    }
    int length = Integer.parseInt(digits.toString());
    if (length > RawText.MOST_BYTES) {
      throw badLength();
    }
    return length;
  }

  private static BadFrame badLength() {
    return new BadFrame("a frame begins with its length, 1 to " + RawText.MOST_BYTES);
  }
}
