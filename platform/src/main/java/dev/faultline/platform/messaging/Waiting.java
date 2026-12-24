package dev.faultline.platform.messaging;

import dev.faultline.platform.messaging.KafkaSender.Refused;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

final class Waiting {

  private record Place(String topic, @Nullable String key) {}

  private record Held(Refused what, Duration delay, Instant until) {}

  private static final Duration FIRST = Duration.ofSeconds(5);
  private static final Duration LONGEST = Duration.ofSeconds(60);

  private final Map<Place, Held> held = new HashMap<>();

  void hold(Refused what, Instant now) {
    held.compute(
        new Place(what.topic(), what.key()),
        (place, before) -> {
          Duration delay = before == null ? FIRST : longer(before.delay());
          return new Held(what, delay, now.plus(delay));
        });
  }

  void forgetPast(Instant now) {
    held.values().removeIf(one -> one.until().plus(LONGEST).isBefore(now));
  }

  List<Refused> at(Instant now) {
    return held.values().stream().filter(one -> one.until().isAfter(now)).map(Held::what).toList();
  }

  private static Duration longer(Duration delay) {
    Duration twice = delay.multipliedBy(2);
    return twice.compareTo(LONGEST) > 0 ? LONGEST : twice;
  }
}
