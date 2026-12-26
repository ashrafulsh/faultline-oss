package dev.faultline.inventory.domain;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

public record RegionMap(
    UUID regionId,
    String region,
    Level level,
    boolean isGrouped,
    List<Spot> spots,
    List<Link> links) {

  public enum Level {
    SITE,
    ELEMENT;

    public String word() {
      return name().toLowerCase(Locale.ROOT);
    }

    public static Optional<Level> of(String word) {
      return Arrays.stream(values()).filter(one -> one.word().equals(word)).findFirst();
    }
  }

  public record Point(int x, int y) {}

  public record Spot(UUID id, String name, Role role, int elements, Point point) {

    Spot at(Point place) {
      return new Spot(id, name, role, elements, place);
    }
  }

  public record Link(UUID from, UUID to, int lines) {}
}
