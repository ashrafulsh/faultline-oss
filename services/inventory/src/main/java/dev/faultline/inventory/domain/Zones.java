package dev.faultline.inventory.domain;

import java.time.ZoneId;
import java.util.List;
import java.util.NavigableSet;
import java.util.TreeSet;
import java.util.regex.Pattern;

public final class Zones {

  private static final Pattern PLACE =
      Pattern.compile(
          "UTC|(Africa|America|Antarctica|Asia|Atlantic|Australia|Europe|Indian|Pacific)/.+");
  private static final NavigableSet<String> ALL = places();

  private Zones() {}

  private static NavigableSet<String> places() {
    NavigableSet<String> places = new TreeSet<>(ZoneId.getAvailableZoneIds());
    places.removeIf(name -> !PLACE.matcher(name).matches());
    return places;
  }

  public static List<String> all() {
    return List.copyOf(ALL);
  }

  static boolean contain(String name) {
    return ALL.contains(name);
  }
}
