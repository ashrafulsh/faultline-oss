package dev.faultline.simnet;

import dev.faultline.simnet.Scenario.Late;
import dev.faultline.simnet.Scenario.Step;
import dev.faultline.simnet.Scenario.Truth;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import java.util.stream.Stream;

record Plan(List<Event> events) {

  record Event(
      Duration begin,
      Duration at,
      Duration sentAt,
      int copies,
      Duration clockOffset,
      String element,
      Kind kind,
      String code,
      String severity,
      String resource,
      String text,
      int port,
      int percent,
      int instance) {}

  private static final int EVERY = 100;
  private static final String ENDED = "cleared";

  static Plan of(Scenario scenario, NetworkModel network, String seed) {
    for (Truth truth : scenario.truth()) {
      Stream.of(List.of(truth.root()), truth.members(), truth.notMembers())
          .flatMap(List::stream)
          .forEach(name -> known(network.knows(name), name));
    }
    List<Event> events = new ArrayList<>();
    Lot lot = new Lot(seed);
    for (Step step : scenario.steps()) {
      add(step, network, lot, events);
    }
    events.sort(Comparator.comparing(Event::at));
    return new Plan(List.copyOf(events));
  }

  long count(Kind kind) {
    return events.stream().filter(event -> event.kind() == kind).mapToLong(Event::copies).sum();
  }

  private static void add(Step step, NetworkModel network, Lot lot, List<Event> events) {
    List<String> elements = elements(step, network);
    int times = step.repeat() == null ? elements.size() : step.repeat().times();
    Duration over = step.repeat() == null ? Duration.ZERO : duration(step.repeat().over());
    for (int turn = 0; turn < times; turn++) {
      int instance = events.size() + 1;
      String element = elements.get(turn % elements.size());
      Duration at = duration(step.at()).plus(over.multipliedBy(turn).dividedBy(times));
      int port = port(step, turn / elements.size());
      events.add(event(step, element, port, at, null, instance, lot, network));
      if (step.clearAfter() == null) {
        continue;
      }
      Duration clearAfter = duration(step.clearAfter());
      if (step.clearedShare() == null) {
        events.add(event(step, element, port, at, clearAfter, instance, lot, network));
      } else if (lot.below("cleared " + instance, EVERY) < step.clearedShare()) {
        long after = 1 + lot.below("after " + instance, clearAfter.toMillis());
        events.add(
            event(step, element, port, at, Duration.ofMillis(after), instance, lot, network));
      }
    }
  }

  private static Event event(
      Step step,
      String element,
      int port,
      Duration begin,
      Duration clearAfter,
      int instance,
      Lot lot,
      NetworkModel network) {
    boolean isEnd = clearAfter != null;
    Kind kind = isEnd ? step.kind().end() : step.kind();
    Duration at = isEnd ? begin.plus(clearAfter) : begin;
    String mark = kind + (isEnd ? " end " : " ") + instance;
    boolean lost = isChosen(step.loss(), "lost " + mark, lot);
    int copies = isChosen(step.duplicate(), "twice " + mark, lot) ? 2 : 1;
    String severity = step.severity() == null ? "major" : step.severity().toLowerCase(Locale.ROOT);
    return new Event(
        begin,
        at,
        at.plus(isEnd ? Duration.ZERO : delay(step.late(), mark, lot)),
        lost ? 0 : copies,
        step.clockOffset() == null ? Duration.ZERO : duration(step.clockOffset()),
        element,
        kind,
        step.code() == null ? "" : step.code(),
        isEnd ? ENDED : severity,
        resource(step, kind, element, port, network),
        step.text() == null ? "" : step.text(),
        port,
        step.percent() == null ? 0 : step.percent(),
        instance);
  }

  private static int port(Step step, int round) {
    int first = step.port() == null ? 1 : step.port();
    return step.ports() == null ? first : first + round % step.ports();
  }

  private static String resource(
      Step step, Kind kind, String element, int port, NetworkModel network) {
    if (kind == Kind.LINK_DOWN || kind == Kind.LINK_UP) {
      return element + "/if" + port;
    }
    if (step.resource() == null) {
      return element;
    }
    return network.knows(step.resource())
        ? step.resource()
        : element + "/" + step.resource().replace("*", String.valueOf(port));
  }

  private static Duration delay(Late late, String mark, Lot lot) {
    if (late == null || !isChosen(late.share(), "late " + mark, lot)) {
      return Duration.ZERO;
    }
    Duration from = duration(late.from());
    long range = duration(late.to()).minus(from).toMillis();
    return from.plusMillis(lot.below("delay " + mark, range + 1));
  }

  private static boolean isChosen(Integer share, String question, Lot lot) {
    return share != null && lot.below(question, EVERY) < share;
  }

  private static List<String> elements(Step step, NetworkModel network) {
    List<String> found =
        step.element().stream().flatMap(name -> named(name, network)).distinct().toList();
    if (found.isEmpty()) {
      throw new IllegalArgumentException("the step at " + step.at() + " names no element");
    }
    return found;
  }

  private static Stream<String> named(String name, NetworkModel network) {
    if (!name.contains("*")) {
      known(network.senders().contains(name), name);
      return Stream.of(name);
    }
    Pattern wanted = Pattern.compile(Pattern.quote(name).replace("*", "\\E.*\\Q"));
    return network.senders().stream().filter(wanted.asMatchPredicate());
  }

  private static void known(boolean isKnown, String name) {
    if (!isKnown) {
      throw new IllegalArgumentException("the network has no " + name);
    }
  }

  static Duration duration(String text) {
    return Duration.parse(
        text.endsWith("ms")
            ? "PT" + Long.parseLong(text.substring(0, text.length() - 2)) / 1000.0 + "S"
            : (text.endsWith("d") ? "P" : "PT") + text.toUpperCase(Locale.ROOT));
  }
}
