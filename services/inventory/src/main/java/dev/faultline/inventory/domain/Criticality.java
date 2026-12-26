package dev.faultline.inventory.domain;

import java.util.Arrays;
import java.util.Locale;
import java.util.Optional;

public enum Criticality {
  EMERGENCY,
  HIGH,
  NORMAL;

  public String word() {
    return name().toLowerCase(Locale.ROOT);
  }

  public static Optional<Criticality> of(String word) {
    return Arrays.stream(values()).filter(one -> one.word().equals(word)).findFirst();
  }
}
