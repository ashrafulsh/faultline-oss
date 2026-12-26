package dev.faultline.intake.domain;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;

public record Passphrases(String auth, String privacy) {

  private static final Pattern GOOD = Pattern.compile("[\\x20-\\x7E]{8,64}");

  public boolean areGiven() {
    return auth != null || privacy != null;
  }

  public Map<String, String> faults() {
    Map<String, String> faults = new LinkedHashMap<>();
    if (auth == null || !GOOD.matcher(auth).matches()) {
      faults.put("authPassphrase", "must have 8 to 64 letters, digits or signs of ASCII");
    }
    if (privacy == null || !GOOD.matcher(privacy).matches()) {
      faults.put("privacyPassphrase", "must have 8 to 64 letters, digits or signs of ASCII");
    } else if (privacy.equals(auth)) {
      faults.put("privacyPassphrase", "must differ from the first passphrase");
    }
    return faults;
  }

  @Override
  public String toString() {
    return "Passphrases[***]";
  }
}
