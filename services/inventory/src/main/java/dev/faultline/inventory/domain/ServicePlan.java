package dev.faultline.inventory.domain;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;

public record ServicePlan(
    String name,
    String code,
    ServiceKind kind,
    Criticality criticality,
    ServiceState state,
    String customerRef) {

  private static final Pattern CODE = Pattern.compile("[A-Z0-9][A-Z0-9-]{2,39}");
  private static final Pattern CONTROL = Pattern.compile("[\\p{Cntrl}\\p{Cs}]");
  private static final int LONGEST = 120;

  public ServicePlan {
    name = name == null ? "" : name.strip();
    code = code == null ? "" : code;
    customerRef = customerRef == null || customerRef.isBlank() ? null : customerRef.strip();
  }

  public Map<String, String> faults() {
    Map<String, String> faults = new LinkedHashMap<>();
    if (!isName(name)) {
      faults.put("name", "must have 1 to 120 characters in one line");
    }
    if (!CODE.matcher(code).matches()) {
      faults.put("code", "must have 3 to 40 capital letters, digits or - and not begin with -");
    }
    if (kind == null) {
      faults.put("kind", "must be CUSTOMER or RESOURCE_FACING");
    }
    if (criticality == null) {
      faults.put("criticality", "must be emergency, high or normal");
    }
    if (state == null) {
      faults.put("state", "must be one of the values in the list");
    }
    if (customerRef != null && !isLine(customerRef, LONGEST)) {
      faults.put("customerRef", "must have at most 120 characters in one line");
    }
    return faults;
  }

  public static boolean isName(String text) {
    return !text.isBlank() && isLine(text, LONGEST);
  }

  static boolean isLine(String text, int longest) {
    return text.codePointCount(0, text.length()) <= longest && !CONTROL.matcher(text).find();
  }
}
