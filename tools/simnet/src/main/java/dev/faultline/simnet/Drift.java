package dev.faultline.simnet;

import dev.faultline.simnet.Element.Neighbour;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

record Drift(
    List<String> missing,
    List<Unexpected> unexpected,
    List<Mismatch> mismatches,
    List<Swap> links) {

  record Unexpected(String like, String name, int port) {}

  record Mismatch(
      String element,
      String serial,
      String vendor,
      String model,
      String systemName,
      Integer port,
      Integer megabits) {}

  record Swap(String one, int onePort, String other, int otherPort) {}

  static Drift read(Path file) throws IOException {
    return Scenario.read(file, Drift.class);
  }

  List<Element> of(List<Element> agents) {
    Map<String, Element> found = new TreeMap<>();
    agents.forEach(agent -> found.put(agent.name(), agent));
    if (missing.stream().noneMatch(found::containsKey)) {
      return agents;
    }
    unexpected.forEach(
        one -> found.put(one.name(), known(found, one.like()).copy(one.name(), one.port())));
    mismatches.forEach(one -> found.put(one.element(), known(found, one.element()).with(one)));
    for (Swap swap : links) {
      Element one = known(found, swap.one());
      Element other = known(found, swap.other());
      found.put(one.name(), one.joined(swap.onePort(), other.name(), swap.otherPort()));
      found.put(other.name(), other.joined(swap.otherPort(), one.name(), swap.onePort()));
    }
    missing.forEach(name -> found.remove(known(found, name).name()));
    return List.copyOf(found.values());
  }

  private static Element known(Map<String, Element> agents, String name) {
    Element found = agents.get(name);
    if (found == null) {
      throw new IllegalArgumentException("no agent is named " + name);
    }
    return found;
  }

  static Map<Integer, Neighbour> joined(
      Map<Integer, Neighbour> neighbours, int port, Neighbour neighbour) {
    Map<Integer, Neighbour> changed = new TreeMap<>(neighbours);
    changed.put(port, neighbour);
    return changed;
  }
}
