package dev.faultline.intake.domain;

import java.util.Locale;

public enum Rejection {
  UNKNOWN_ENGINE,
  UNKNOWN_USER,
  BAD_DIGEST,
  WRONG_SECRET,
  NOT_IN_WINDOW,
  DECRYPT,
  UNSUPPORTED_LEVEL,
  MALFORMED,
  UNREGISTERED,
  ADDRESS_MISMATCH;

  public String word() {
    return name().toLowerCase(Locale.ROOT);
  }
}
