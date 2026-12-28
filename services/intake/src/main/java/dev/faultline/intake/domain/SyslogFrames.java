package dev.faultline.intake.domain;

import java.io.BufferedInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;

public final class SyslogFrames {

  public static final class BadFrame extends IOException {

    BadFrame(String message) {
      super(message);
    }
  }

  private static final int END = -1;
  private static final int BASE = 10;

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
    int length = 0;
    for (int sign = first; length == 0 || sign != ' '; sign = in.read()) {
      if (sign == END) {
        throw new EOFException();
      }
      length = length * BASE + sign - '0';
      if (sign < '0' || sign > '9' || length == 0 || length > RawText.MOST_BYTES) {
        throw new BadFrame("a frame begins with its length, 1 to " + RawText.MOST_BYTES);
      }
    }
    return length;
  }
}
