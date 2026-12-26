package dev.faultline.inventory.domain;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

public record Graph(
    Node start, List<Step> nodes, List<Edge> edges, int depth, Cut cut, long topoVersion) {

  public enum Direction {
    UPSTREAM,
    DOWNSTREAM;

    public String word() {
      return name().toLowerCase(Locale.ROOT);
    }

    public static Optional<Direction> of(String word) {
      return Arrays.stream(values()).filter(one -> one.word().equals(word)).findFirst();
    }
  }

  public enum Cut {
    DEPTH,
    NODES,
    EDGES
  }

  public record Step(Node node, int level) {}

  public record Edge(UUID dependent, UUID provider, String reason, UUID groupId, int minUp) {}
}
