package dev.faultline.inventory.domain;

import java.util.Arrays;
import java.util.Locale;
import java.util.Optional;

public enum ServiceState {
  DESIGNED,
  ACTIVE,
  SUSPENDED,
  TERMINATED;

  public String word() {
    return name().toLowerCase(Locale.ROOT);
  }

  public static Optional<ServiceState> of(String word) {
    return Arrays.stream(values()).filter(one -> one.word().equals(word)).findFirst();
  }

  public boolean mayBecome(ServiceState next) {
    return switch (this) {
      case DESIGNED -> next == ACTIVE || next == TERMINATED;
      case ACTIVE -> next == SUSPENDED || next == TERMINATED;
      case SUSPENDED -> next == ACTIVE || next == TERMINATED;
      case TERMINATED -> false;
    };
  }

  public boolean mayGo() {
    return this == DESIGNED || this == TERMINATED;
  }
}
