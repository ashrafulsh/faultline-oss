package dev.faultline.intake.application;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
class VesRepeats {

  private static final Duration KEPT = Duration.ofMinutes(15);
  private static final int MOST_OF_A_SOURCE = 20_000;
  private static final int MOST = 300_000;

  private final Clock clock;
  private final Map<UUID, Map<UUID, Instant>> stored = new HashMap<>();
  private final Set<UUID> onTheirWay = new HashSet<>();
  private int size;

  VesRepeats(Clock clock) {
    this.clock = clock;
  }

  synchronized Optional<Set<UUID>> claim(UUID source, Set<UUID> ids) {
    if (ids.stream().anyMatch(onTheirWay::contains)) {
      return Optional.empty();
    }
    Map<UUID, Instant> known = stored.getOrDefault(source, Map.of());
    Instant oldest = clock.instant().minus(KEPT);
    Set<UUID> unknown = new LinkedHashSet<>(ids);
    unknown.removeIf(id -> known.getOrDefault(id, Instant.MIN).isAfter(oldest));
    onTheirWay.addAll(unknown);
    return Optional.of(unknown);
  }

  synchronized void end(UUID source, Set<UUID> ids, boolean areStored) {
    onTheirWay.removeAll(ids);
    if (areStored) {
      Map<UUID, Instant> known = stored.computeIfAbsent(source, first -> new LinkedHashMap<>());
      Instant now = clock.instant();
      ids.forEach(id -> remember(known, id, now));
    }
  }

  private void remember(Map<UUID, Instant> known, UUID id, Instant now) {
    if (known.remove(id) != null) {
      size--;
    }
    if (known.size() == MOST_OF_A_SOURCE || size == MOST) {
      Map<UUID, Instant> full = known.isEmpty() ? anyOther() : known;
      full.remove(full.keySet().iterator().next());
      size--;
    }
    known.put(id, now);
    size++;
  }

  private Map<UUID, Instant> anyOther() {
    return stored.values().stream().filter(known -> !known.isEmpty()).findFirst().orElseThrow();
  }

  @Scheduled(fixedDelay = 1, timeUnit = TimeUnit.MINUTES)
  synchronized void forgetTheOld() {
    Instant oldest = clock.instant().minus(KEPT);
    stored.values().forEach(known -> forgetBefore(oldest, known));
    stored.values().removeIf(Map::isEmpty);
  }

  private void forgetBefore(Instant oldest, Map<UUID, Instant> known) {
    Iterator<Instant> times = known.values().iterator();
    while (times.hasNext() && !times.next().isAfter(oldest)) {
      times.remove();
      size--;
    }
  }

  synchronized int size() {
    return size;
  }
}
