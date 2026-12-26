package dev.faultline.simnet;

import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;

final class Tally {

  record Line(String scenario, Channel channel, Kind kind, long sent) {}

  private record Key(String scenario, Channel channel, Kind kind) {}

  private final Map<Key, LongAdder> sent = new ConcurrentHashMap<>();

  void add(String scenario, Channel channel, Kind kind) {
    sent.computeIfAbsent(new Key(scenario, channel, kind), key -> new LongAdder()).increment();
  }

  List<Line> lines() {
    return sent.entrySet().stream()
        .map(
            entry ->
                new Line(
                    entry.getKey().scenario(),
                    entry.getKey().channel(),
                    entry.getKey().kind(),
                    entry.getValue().sum()))
        .sorted(
            Comparator.comparing(Line::scenario)
                .thenComparing(Line::channel)
                .thenComparing(Line::kind))
        .toList();
  }

  void clear() {
    sent.clear();
  }
}
