package dev.faultline.inventory.domain;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;

public record NewTenant(String slug, String name, String zone) {

  private static final Pattern SLUG = Pattern.compile("[a-z][a-z0-9-]{2,30}");
  private static final Pattern CONTROL = Pattern.compile("\\p{Cntrl}");
  private static final int SHORTEST_NAME = 2;
  private static final int LONGEST_NAME = 80;

  public static NewTenant of(String slug, String name, String zone) {
    return new NewTenant(text(slug), text(name).strip(), text(zone));
  }

  private static String text(String value) {
    return value == null ? "" : value;
  }

  public Map<String, String> faults() {
    Map<String, String> faults = new LinkedHashMap<>();
    if (!SLUG.matcher(slug).matches()) {
      faults.put(
          "slug", "must begin with a small letter and have 3 to 31 small letters, digits or -");
    }
    int length = name.codePointCount(0, name.length());
    if (length < SHORTEST_NAME || length > LONGEST_NAME || CONTROL.matcher(name).find()) {
      faults.put("name", "must have 2 to 80 characters in one line");
    }
    if (!Zones.contain(zone)) {
      faults.put("zone", "must be one of the time zones in the list");
    }
    return faults;
  }
}
