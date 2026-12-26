package dev.faultline.inventory.domain;

import java.util.List;
import java.util.UUID;

public record Group(UUID id, String name, int minUp, List<Node> providers) {

  public Need need() {
    return new Need(name, minUp, providers.stream().map(Node::ref).toList());
  }
}
