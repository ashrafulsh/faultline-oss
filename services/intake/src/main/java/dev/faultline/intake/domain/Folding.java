package dev.faultline.intake.domain;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

public final class Folding<P> {

  public static final int UNFOLDED = 50;
  public static final int MOST = 1_000;
  public static final Duration WINDOW = Duration.ofSeconds(1);

  public record Folded<P>(SourceEvent event, List<P> parts) {}

  private final List<P> parts = new ArrayList<>();
  private @Nullable SourceEvent first;
  private @Nullable SourceEvent last;
  private long second = Long.MIN_VALUE;
  private int inSecond;

  public List<Folded<P>> add(SourceEvent event, P part) {
    List<Folded<P>> ready = new ArrayList<>(2);
    if (event.receivedAt().getEpochSecond() != second) {
      second = event.receivedAt().getEpochSecond();
      inSecond = 0;
      ready.addAll(rest());
    }
    inSecond++;
    if (inSecond <= UNFOLDED) {
      ready.add(new Folded<>(event, List.of(part)));
      return ready;
    }
    if (last != null && (parts.size() == MOST || !isSame(last, event))) {
      ready.addAll(rest());
    }
    if (first == null) {
      first = event;
    }
    last = event;
    parts.add(part);
    return ready;
  }

  public List<Folded<P>> overdue(Instant now) {
    return first == null || now.isBefore(first.receivedAt().plus(WINDOW)) ? List.of() : rest();
  }

  public List<Folded<P>> rest() {
    if (first == null || last == null) {
      return List.of();
    }
    Instant earliest =
        first.receivedAt().isBefore(last.receivedAt()) ? first.receivedAt() : last.receivedAt();
    Folded<P> folded = new Folded<>(last.repeated(parts.size(), earliest), List.copyOf(parts));
    first = null;
    last = null;
    parts.clear();
    return List.of(folded);
  }

  static boolean isSame(SourceEvent one, SourceEvent other) {
    return one.channel() == other.channel()
        && one.trust() == other.trust()
        && one.truncated() == other.truncated()
        && Objects.equals(one.elementId(), other.elementId())
        && Objects.equals(one.snmp(), other.snmp())
        && Objects.equals(one.syslog(), other.syslog())
        && Objects.equals(one.ves(), other.ves());
  }
}
