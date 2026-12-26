package dev.faultline.inventory.domain;

import dev.faultline.inventory.domain.RegionMap.Link;
import dev.faultline.inventory.domain.RegionMap.Point;
import dev.faultline.inventory.domain.RegionMap.Spot;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

public final class MapLayout {

  private static final int RING = 260;
  private static final int STAGGER = 70;
  private static final int ROWS = 3;
  private static final int APART = 80;
  private static final int CLOSEST = 24;
  private static final Comparator<Spot> ORDER =
      Comparator.comparing(MapLayout::rank).thenComparing(Spot::name).thenComparing(Spot::id);

  private final List<Spot> spots;
  private final Map<UUID, Set<UUID>> neighbours;
  private final Map<UUID, List<Spot>> below = new HashMap<>();
  private final Map<UUID, UUID> above = new HashMap<>();
  private final Map<UUID, Integer> leaves = new HashMap<>();
  private final Map<UUID, Point> drawn = new HashMap<>();
  private final Map<UUID, Point> places = new HashMap<>();
  private final Map<Point, List<Point>> taken = new HashMap<>();

  private MapLayout(List<Spot> spots, List<Link> links) {
    this.spots = spots.stream().sorted(ORDER).toList();
    this.neighbours = neighbours(links);
  }

  public static List<Spot> placed(List<Spot> spots, List<Link> links) {
    if (spots.stream().allMatch(spot -> spot.point() != null)) {
      return spots;
    }
    MapLayout layout = new MapLayout(spots, links);
    layout.settle(layout.draw());
    return spots.stream().map(spot -> spot.at(layout.places.get(spot.id()))).toList();
  }

  public static List<Spot> toKeep(List<Spot> before, List<Spot> placed, List<Link> links) {
    Set<UUID> joined = neighbours(links).keySet();
    Set<UUID> standing =
        before.stream()
            .filter(spot -> spot.point() != null)
            .map(Spot::id)
            .collect(Collectors.toSet());
    return placed.stream()
        .filter(spot -> joined.contains(spot.id()) && !standing.contains(spot.id()))
        .toList();
  }

  private static Map<UUID, Set<UUID>> neighbours(List<Link> links) {
    Map<UUID, Set<UUID>> neighbours = new HashMap<>();
    for (Link link : links) {
      neighbours.computeIfAbsent(link.from(), id -> new LinkedHashSet<>()).add(link.to());
      neighbours.computeIfAbsent(link.to(), id -> new LinkedHashSet<>()).add(link.from());
    }
    return neighbours;
  }

  private static int rank(Spot spot) {
    return spot.role() == null ? Role.values().length : spot.role().ordinal();
  }

  private List<Spot> draw() {
    List<Spot> joined = spots.stream().filter(spot -> neighbours.containsKey(spot.id())).toList();
    List<Spot> found = new ArrayList<>();
    List<Spot> middle = tree(joined, found);
    List<Spot> wide = middle.stream().filter(spot -> !below.get(spot.id()).isEmpty()).toList();
    List<Spot> bare = middle.stream().filter(spot -> below.get(spot.id()).isEmpty()).toList();
    int all = wide.stream().mapToInt(spot -> leaves.get(spot.id())).sum();
    double least = (double) all / Math.max(wide.size(), 1);
    double shares = wide.stream().mapToDouble(spot -> share(spot, least)).sum();
    int radius = middle.size() == 1 ? 0 : wideEnough(middle.size());
    double begin = 0;
    for (Spot spot : wide) {
      double width = 2 * Math.PI * share(spot, least) / shares;
      fan(spot, radius, begin, width);
      begin += width;
    }
    for (int number = 0; number < bare.size(); number++) {
      drawn.put(bare.get(number).id(), point(2 * Math.PI * number / bare.size(), radius));
    }
    return found;
  }

  private double share(Spot spot, double least) {
    return Math.max(leaves.get(spot.id()), least);
  }

  private static int wideEnough(int roots) {
    return Math.max(RING / 2, (int) Math.ceil(roots * APART / Math.PI));
  }

  private List<Spot> tree(List<Spot> joined, List<Spot> found) {
    Map<UUID, Spot> known = new HashMap<>();
    joined.forEach(spot -> known.put(spot.id(), spot));
    Set<UUID> seen = new HashSet<>();
    int best = joined.stream().mapToInt(MapLayout::rank).min().orElse(0);
    List<Spot> middle =
        new ArrayList<>(joined.stream().filter(spot -> rank(spot) == best).toList());
    follow(middle, known, seen, found);
    for (Spot spot : joined) {
      if (!seen.contains(spot.id())) {
        middle.add(spot);
        follow(List.of(spot), known, seen, found);
      }
    }
    for (Spot spot : found.reversed()) {
      int sum = below.get(spot.id()).stream().mapToInt(child -> leaves.get(child.id())).sum();
      leaves.put(spot.id(), Math.max(sum, 1));
    }
    return middle;
  }

  private void follow(List<Spot> from, Map<UUID, Spot> known, Set<UUID> seen, List<Spot> found) {
    Deque<Spot> waiting = new ArrayDeque<>(from);
    from.forEach(spot -> seen.add(spot.id()));
    while (!waiting.isEmpty()) {
      Spot spot = waiting.poll();
      found.add(spot);
      List<Spot> next =
          neighbours.get(spot.id()).stream()
              .filter(known::containsKey)
              .filter(seen::add)
              .map(known::get)
              .sorted(ORDER)
              .toList();
      below.put(spot.id(), next);
      next.forEach(child -> above.put(child.id(), spot.id()));
      waiting.addAll(next);
    }
  }

  private void fan(Spot root, int start, double begin, double width) {
    record Part(Spot spot, int distance, int row, double begin, double width) {}
    Deque<Part> waiting = new ArrayDeque<>(List.of(new Part(root, start, 0, begin, width)));
    while (!waiting.isEmpty()) {
      Part part = waiting.poll();
      double angle = part.begin() + part.width() / 2;
      int distance = part.distance() + part.row() * STAGGER;
      drawn.put(part.spot().id(), point(angle, distance));
      double at = part.begin();
      List<Spot> children = below.get(part.spot().id());
      double each = part.width() / leaves.get(part.spot().id());
      for (int number = 0; number < children.size(); number++) {
        Spot child = children.get(number);
        double share = leaves.get(child.id()) * each;
        int row = below.get(child.id()).isEmpty() ? number % ROWS : 0;
        int next = part.distance() + RING + (part.distance() > start ? ROWS * STAGGER : 0);
        waiting.add(new Part(child, next, row, at, share));
        at += share;
      }
    }
  }

  private static Point point(double angle, int distance) {
    return new Point(
        (int) Math.round(distance * Math.cos(angle)), (int) Math.round(distance * Math.sin(angle)));
  }

  private void settle(List<Spot> found) {
    spots.stream()
        .filter(spot -> spot.point() != null)
        .forEach(spot -> stand(spot.id(), spot.point()));
    found.stream()
        .filter(spot -> !places.containsKey(spot.id()))
        .forEach(spot -> stand(spot.id(), free(besideWhatStands(spot.id()))));
    alone(spots.stream().filter(spot -> !places.containsKey(spot.id())).toList());
  }

  private Point besideWhatStands(UUID id) {
    Point wanted = drawn.get(id);
    UUID parent = above.get(id);
    UUID anchor =
        parent != null
            ? parent
            : neighbours.get(id).stream().filter(places::containsKey).findFirst().orElse(null);
    if (anchor == null || !drawn.containsKey(anchor)) {
      return wanted;
    }
    Point stands = places.get(anchor);
    Point was = drawn.get(anchor);
    return new Point(wanted.x() + stands.x() - was.x(), wanted.y() + stands.y() - was.y());
  }

  private void alone(List<Spot> others) {
    int columns = (int) Math.ceil(Math.sqrt(others.size() * 4.0));
    int top = places.values().stream().mapToInt(Point::y).max().orElse(-RING) + RING;
    for (int number = 0; number < others.size(); number++) {
      int x = number % columns * APART - columns * APART / 2;
      places.put(others.get(number).id(), new Point(x, top + number / columns * APART));
    }
  }

  private void stand(UUID id, Point place) {
    places.put(id, place);
    taken.computeIfAbsent(field(place, 0, 0), key -> new ArrayList<>()).add(place);
  }

  private Point free(Point wanted) {
    double far = Math.hypot(wanted.x(), wanted.y());
    double x = far == 0 ? 1 : wanted.x() / far;
    double y = far == 0 ? 0 : wanted.y() / far;
    Point place = wanted;
    for (int step = 1; isTaken(place); step++) {
      place =
          new Point(
              (int) Math.round(wanted.x() + x * step * CLOSEST),
              (int) Math.round(wanted.y() + y * step * CLOSEST));
    }
    return place;
  }

  private boolean isTaken(Point place) {
    for (int across = -1; across <= 1; across++) {
      for (int down = -1; down <= 1; down++) {
        for (Point other : taken.getOrDefault(field(place, across, down), List.of())) {
          if (Math.hypot(place.x() - other.x(), place.y() - other.y()) < CLOSEST) {
            return true;
          }
        }
      }
    }
    return false;
  }

  private static Point field(Point point, int across, int down) {
    return new Point(
        Math.floorDiv(point.x(), CLOSEST) + across, Math.floorDiv(point.y(), CLOSEST) + down);
  }
}
