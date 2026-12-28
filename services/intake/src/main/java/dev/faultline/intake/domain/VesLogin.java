package dev.faultline.intake.domain;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

public record VesLogin(Sender sender, String secretHash) {

  public boolean opens(String secret) {
    return MessageDigest.isEqual(
        secretHash.getBytes(StandardCharsets.US_ASCII),
        Binding.hash(secret).getBytes(StandardCharsets.US_ASCII));
  }

  @Override
  public String toString() {
    return "VesLogin[" + sender + "]";
  }
}
