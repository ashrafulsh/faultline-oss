package dev.faultline.platform.messaging;

import org.jspecify.annotations.Nullable;

public final class MessageRefused extends RuntimeException {

  private static final long serialVersionUID = 1L;

  public MessageRefused(String reason, @Nullable Throwable cause) {
    super(reason, cause);
  }
}
