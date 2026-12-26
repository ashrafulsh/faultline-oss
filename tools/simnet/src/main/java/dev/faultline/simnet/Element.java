package dev.faultline.simnet;

import java.util.List;
import java.util.Map;

record Element(
    String name,
    String site,
    String vendor,
    String model,
    String serial,
    int agentPort,
    List<Port> ports,
    Map<Integer, Neighbour> neighbours) {

  record Neighbour(String element, int port) {}

  byte[] engineId() {
    return EngineIds.of(name);
  }
}
