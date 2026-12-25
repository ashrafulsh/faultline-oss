package dev.faultline.inventory.domain;

import java.util.Arrays;
import java.util.Optional;

public enum Lifecycle {
  PLANNED("planned"),
  INSTALLED("installed"),
  PENDING_REMOVAL("pendingRemoval"),
  REMOVED("removed");

  private final String word;

  Lifecycle(String word) {
    this.word = word;
  }

  public String word() {
    return word;
  }

  public static Optional<Lifecycle> of(String word) {
    return Arrays.stream(values()).filter(one -> one.word.equals(word)).findFirst();
  }

  public boolean mayBecome(Lifecycle next) {
    return switch (this) {
      case PLANNED -> next == INSTALLED || next == REMOVED;
      case INSTALLED -> next == PENDING_REMOVAL;
      case PENDING_REMOVAL -> next == INSTALLED || next == REMOVED;
      case REMOVED -> false;
    };
  }
}
