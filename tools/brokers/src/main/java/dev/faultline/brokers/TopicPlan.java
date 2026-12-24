package dev.faultline.brokers;

import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Stream;

public record TopicPlan(
    String name, String owner, int partitions, Integer days, Map<String, List<String>> readers) {

  record Reader(String service, String group) {

    boolean isOnePerInstance() {
      return group.endsWith("*");
    }

    String groupOrItsBeginning() {
      return isOnePerInstance() ? group.substring(0, group.length() - 1) : group;
    }
  }

  private static final Pattern NAME = Pattern.compile("[a-z]+\\.[a-z]+(-[a-z]+)*\\.v[1-9]\\d?");
  private static final Pattern GROUP = Pattern.compile("[a-z]+(-[a-z]+)+(-\\*)?");

  public TopicPlan {
    readers = readers == null ? Map.of() : Map.copyOf(readers);
    check(name != null && NAME.matcher(name).matches(), "is no name of a topic: " + name);
    check(owner != null && name.startsWith(owner + "."), name + " does not begin with its owner");
    check(partitions >= 1 && partitions <= 48, name + " needs 1 to 48 partitions");
    check(days == null || days >= 1 && days <= 7, name + " is kept 1 to 7 days or compacted");
    readers.forEach(
        (service, groups) ->
            groups.forEach(
                group ->
                    check(
                        GROUP.matcher(group).matches() && group.startsWith(service + "-"),
                        "the group " + group + " does not begin with its service " + service)));
  }

  Stream<Reader> everyReader() {
    return readers.entrySet().stream()
        .flatMap(
            entry -> entry.getValue().stream().map(group -> new Reader(entry.getKey(), group)));
  }

  String deadLettersOf(Reader reader) {
    return name + ".dlt." + reader.group();
  }

  private static void check(boolean right, String otherwise) {
    if (!right) {
      throw new IllegalArgumentException(otherwise);
    }
  }
}
