package dev.faultline.inventory.domain;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;

public record Plan(
    Kind kind,
    Role role,
    String name,
    Lifecycle lifecycle,
    String vendor,
    String model,
    String serial,
    Endpoint management,
    Map<String, Object> planned) {

  private static final Pattern NAME = Pattern.compile("[^/=\\p{Cntrl}\\p{Cs}]+");
  private static final Pattern CONTROL = Pattern.compile("[\\p{Cntrl}\\p{Cs}]");
  private static final Pattern SERIAL = Pattern.compile("[A-Za-z0-9-]{4,40}");
  private static final Pattern KEY = Pattern.compile("[A-Za-z][A-Za-z0-9]{0,39}");
  private static final int LONGEST_NAME = 120;
  private static final int LONGEST_MAKER = 80;
  private static final int LONGEST_VALUE = 200;
  private static final int MOST_VALUES = 20;

  public Plan {
    name = name == null ? "" : name.strip();
    vendor = orNothing(vendor);
    model = orNothing(model);
    serial = orNothing(serial);
    planned = planned == null ? Map.of() : planned;
  }

  private static String orNothing(String text) {
    return text == null || text.isBlank() ? null : text.strip();
  }

  public Map<String, String> faults() {
    Map<String, String> faults = new LinkedHashMap<>();
    if (kind == null) {
      faults.put("kind", "must be one of the kinds in the list");
    } else if (kind == Kind.MANAGED_ELEMENT && role == null) {
      faults.put("role", "must be chosen for a managed element");
    } else if (kind != Kind.MANAGED_ELEMENT && role != null) {
      faults.put("role", "only a managed element has a role");
    }
    if (!isName(name)) {
      faults.put("name", "must have 1 to 120 characters in one line without / and =");
    }
    if (lifecycle == null || lifecycle == Lifecycle.REMOVED) {
      faults.put("lifecycle", "must be planned, installed or pendingRemoval");
    }
    if (!isOneLine(vendor, LONGEST_MAKER)) {
      faults.put("vendor", "must have at most 80 characters in one line");
    }
    if (!isOneLine(model, LONGEST_MAKER)) {
      faults.put("model", "must have at most 80 characters in one line");
    }
    if (serial != null && !SERIAL.matcher(serial).matches()) {
      faults.put("serial", "must have 4 to 40 letters, digits or -");
    }
    managementFaults(faults);
    if (planned.size() > MOST_VALUES || !planned.entrySet().stream().allMatch(Plan::isUsable)) {
      faults.put(
          "planned",
          "may have 20 values: words of at most 200 characters, whole numbers, true or false");
    }
    return faults;
  }

  private void managementFaults(Map<String, String> faults) {
    if (management == null) {
      return;
    }
    if (kind != Kind.MANAGED_ELEMENT) {
      faults.put("management", "only a managed element has a management address");
    } else if (!management.hasAddress()) {
      faults.put("management/address", "must be an IPv4 or IPv6 address, not a name");
    } else if (!management.hasPort()) {
      faults.put("management/port", "must be between 1 and 65535");
    }
  }

  public static boolean isName(String text) {
    return NAME.matcher(text).matches() && lengthOf(text) <= LONGEST_NAME;
  }

  private static boolean isOneLine(String text, int longest) {
    return text == null || lengthOf(text) <= longest && !CONTROL.matcher(text).find();
  }

  private static boolean isUsable(Map.Entry<String, Object> entry) {
    return KEY.matcher(entry.getKey()).matches()
        && switch (entry.getValue()) {
          case String text -> isOneLine(text, LONGEST_VALUE);
          case Integer _, Long _, Boolean _ -> true;
          case null, default -> false;
        };
  }

  private static int lengthOf(String text) {
    return text.codePointCount(0, text.length());
  }
}
