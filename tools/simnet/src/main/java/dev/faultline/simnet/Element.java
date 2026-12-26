package dev.faultline.simnet;

import dev.faultline.simnet.Drift.Mismatch;
import java.util.List;
import java.util.Map;

record Element(
    String name,
    String systemName,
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

  Element copy(String newName, int port) {
    return new Element(newName, newName, site, vendor, model, "LAB-" + port, port, ports, Map.of());
  }

  Element with(Mismatch one) {
    return new Element(
        name,
        or(one.systemName(), systemName),
        site,
        or(one.vendor(), vendor),
        or(one.model(), model),
        or(one.serial(), serial),
        agentPort,
        ports.stream()
            .map(port -> port.is(one.port()) ? port.withSpeed(one.megabits()) : port)
            .toList(),
        neighbours);
  }

  Element joined(int port, String other, int otherPort) {
    return new Element(
        name,
        systemName,
        site,
        vendor,
        model,
        serial,
        agentPort,
        ports,
        Drift.joined(neighbours, port, new Neighbour(other, otherPort)));
  }

  private static String or(String changed, String planned) {
    return changed == null ? planned : changed;
  }
}
