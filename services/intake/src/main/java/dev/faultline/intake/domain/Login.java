package dev.faultline.intake.domain;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;

public record Login(
    String name,
    String userName,
    AuthProtocol authProtocol,
    PrivacyProtocol privacyProtocol,
    KeyExtension keyExtension) {

  private static final Pattern USER = Pattern.compile("[A-Za-z0-9._-]{1,32}");
  private static final Pattern CONTROL = Pattern.compile("[\\p{Cntrl}\\p{Cs}]");
  private static final int LONGEST_NAME = 80;

  public Login {
    name = name == null ? "" : name.strip();
    userName = userName == null ? "" : userName;
  }

  public Map<String, String> faults() {
    Map<String, String> faults = new LinkedHashMap<>();
    if (!isName(name)) {
      faults.put("name", "must have 1 to 80 characters in one line");
    }
    if (!USER.matcher(userName).matches()) {
      faults.put("userName", "must have 1 to 32 letters, digits, dots, - or _");
    }
    if (authProtocol == null) {
      faults.put("authProtocol", "must be one of the values in the list");
    }
    if (privacyProtocol == null) {
      faults.put("privacyProtocol", "must be one of the values in the list");
    }
    if (keyExtension == null) {
      faults.put("keyExtension", "must be STANDARD or THREE_DES");
    }
    return faults;
  }

  public static boolean isName(String text) {
    return !text.isBlank()
        && text.codePointCount(0, text.length()) <= LONGEST_NAME
        && !CONTROL.matcher(text).find();
  }

  public boolean isLegacy() {
    return authProtocol == AuthProtocol.SHA_1;
  }

  public Login ofUser(String other) {
    return new Login(name, other, authProtocol, privacyProtocol, keyExtension);
  }

  public Login named(String other) {
    return new Login(other, userName, authProtocol, privacyProtocol, keyExtension);
  }
}
