package dev.faultline.intake.application;

import java.security.SecureRandom;
import java.util.Base64;
import java.util.stream.Collectors;

final class MadeUsers {

  private static final String LETTERS = "abcdefghijklmnopqrstuvwxyz0123456789";
  private static final int MADE_LETTERS = 10;
  private static final int SECRET_BYTES = 32;
  private static final SecureRandom RANDOM = new SecureRandom();

  private MadeUsers() {}

  static String secret() {
    byte[] secret = new byte[SECRET_BYTES];
    RANDOM.nextBytes(secret);
    return Base64.getUrlEncoder().withoutPadding().encodeToString(secret);
  }

  static String one() {
    return RANDOM
        .ints(MADE_LETTERS, 0, LETTERS.length())
        .mapToObj(LETTERS::charAt)
        .map(String::valueOf)
        .collect(Collectors.joining("", "fl", ""));
  }
}
