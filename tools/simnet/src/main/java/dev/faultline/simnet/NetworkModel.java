package dev.faultline.simnet;

import dev.faultline.simnet.Element.Neighbour;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Collectors;

record NetworkModel(List<Element> agents, Set<String> senders, Set<String> names) {

  private static final Set<String> CHILDREN = Set.of("CARD", "PORT", "INTERFACE", "CELL");

  static NetworkModel read(Path folder, String operator) throws IOException {
    List<Map<String, String>> rows = table(folder.resolve(operator + ".csv"));
    Map<String, List<Integer>> ports = new HashMap<>();
    for (Map<String, String> row : rows) {
      if (row.get("kind").equals("INTERFACE")) {
        ports
            .computeIfAbsent(elementOf(row.get("dn")), element -> new ArrayList<>())
            .add(Integer.valueOf(row.get("name").substring("if".length())));
      }
    }
    Map<String, Map<Integer, Neighbour>> neighbours = neighbours(folder, operator);
    return new NetworkModel(
        rows.stream()
            .filter(row -> !row.get("mgmt_port").isEmpty())
            .map(
                row -> {
                  String name = row.get("name");
                  Role role = Role.valueOf(row.get("role"));
                  String serial = row.get("serial");
                  return new Element(
                      name,
                      name,
                      last(row.get("parent_dn")),
                      row.get("vendor"),
                      row.get("model"),
                      serial,
                      Integer.parseInt(row.get("mgmt_port")),
                      ports.get(name).stream()
                          .map(number -> Port.of(role, serial, number))
                          .toList(),
                      neighbours.getOrDefault(name, Map.of()));
                })
            .toList(),
        names(rows, row -> row.get("kind").equals("MANAGED_ELEMENT")),
        names(rows, row -> !CHILDREN.contains(row.get("kind"))));
  }

  static NetworkModel join(List<NetworkModel> networks) {
    return new NetworkModel(
        networks.stream().flatMap(network -> network.agents().stream()).toList(),
        joined(networks, NetworkModel::senders),
        joined(networks, NetworkModel::names));
  }

  private static Set<String> joined(
      List<NetworkModel> networks, Function<NetworkModel, Set<String>> part) {
    return networks.stream()
        .flatMap(network -> part.apply(network).stream())
        .collect(Collectors.toCollection(TreeSet::new));
  }

  NetworkModel with(Optional<Drift> drift) {
    return drift.map(changes -> new NetworkModel(changes.of(agents), senders, names)).orElse(this);
  }

  NetworkModel limitedTo(int most) {
    return new NetworkModel(agents.subList(0, Math.clamp(most, 0, agents.size())), senders, names);
  }

  boolean knows(String resource) {
    return names.contains(resource.split("/", 2)[0]);
  }

  String fingerprint() {
    MessageDigest digest = Digests.sha256();
    for (Element agent : agents) {
      digest.update(agent.toString().getBytes(StandardCharsets.UTF_8));
      digest.update(agent.engineId());
    }
    return HexFormat.of().formatHex(digest.digest());
  }

  private static Map<String, Map<Integer, Neighbour>> neighbours(Path folder, String operator)
      throws IOException {
    Map<String, Map<Integer, Neighbour>> found = new HashMap<>();
    for (Map<String, String> link : table(folder.resolve(operator + "-links.csv"))) {
      Neighbour one = new Neighbour(link.get("one"), Integer.parseInt(link.get("one_port")));
      Neighbour other = new Neighbour(link.get("other"), Integer.parseInt(link.get("other_port")));
      found.computeIfAbsent(one.element(), name -> new TreeMap<>()).put(one.port(), other);
      found.computeIfAbsent(other.element(), name -> new TreeMap<>()).put(other.port(), one);
    }
    return found;
  }

  private static Set<String> names(
      List<Map<String, String>> rows, Predicate<Map<String, String>> wanted) {
    return rows.stream()
        .filter(wanted)
        .map(row -> row.get("name"))
        .collect(Collectors.toCollection(TreeSet::new));
  }

  private static List<Map<String, String>> table(Path file) throws IOException {
    List<String> lines = Files.readAllLines(file);
    List<String> columns = cells(lines.getFirst());
    return lines.stream()
        .skip(1)
        .map(
            line -> {
              List<String> cells = cells(line);
              if (cells.size() != columns.size() || line.indexOf('"') >= 0) {
                throw new IllegalArgumentException(file + " has a row that is not plain: " + line);
              }
              Map<String, String> row = new HashMap<>();
              for (int column = 0; column < cells.size(); column++) {
                row.put(columns.get(column), cells.get(column));
              }
              return row;
            })
        .toList();
  }

  private static List<String> cells(String line) {
    return Arrays.asList(line.split(",", -1));
  }

  private static String elementOf(String dn) {
    String sign = "/ManagedElement=";
    int begin = dn.indexOf(sign) + sign.length();
    return dn.substring(begin, dn.indexOf('/', begin));
  }

  private static String last(String dn) {
    return dn.substring(dn.lastIndexOf('=') + 1);
  }
}
