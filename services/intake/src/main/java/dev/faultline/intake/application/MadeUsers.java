package dev.faultline.intake.application;

import java.security.SecureRandom;
import java.util.stream.Collectors;

final class MadeUsers {

  private static final String LETTERS = "abcdefghijklmnopqrstuvwxyz0123456789";
  private static final int MADE_LETTERS = 10;
  private static final SecureRandom RANDOM = new SecureRandom();

  private MadeUsers() {}

  static String one() {
    return RANDOM
        .ints(MADE_LETTERS, 0, LETTERS.length())
        .mapToObj(LETTERS::charAt)
        .map(String::valueOf)
        .collect(Collectors.joining("", "fl", ""));
  }
}
