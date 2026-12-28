package dev.faultline.intake.application;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.stereotype.Component;

@Component
class WrongSecrets {

  private static final int MOST_TRIES = 5;
  private static final int MOST_CALLERS = 10_000;
  private static final Duration DELAY = Duration.ofSeconds(60);
  private static final Tries NONE = new Tries(0, Instant.EPOCH);

  private record Caller(String user, String address) {}

  private record Tries(int count, Instant last) {}

  private final Clock clock;
  private final Map<Caller, Tries> tries = new LinkedHashMap<>();

  WrongSecrets(Clock clock) {
    this.clock = clock;
  }

  synchronized long secondsToWait(String user, String address) {
    Tries known = recent(new Caller(user, address));
    return known.count() < MOST_TRIES
        ? 0
        : Duration.between(clock.instant(), known.last().plus(DELAY))
            .plusSeconds(1)
            .minusNanos(1)
            .toSeconds();
  }

  synchronized void wrong(String user, String address) {
    Caller caller = new Caller(user, address);
    int count = recent(caller).count() + 1;
    tries.remove(caller);
    if (tries.size() == MOST_CALLERS) {
      tries.remove(tries.keySet().iterator().next());
    }
    tries.put(caller, new Tries(count, clock.instant()));
  }

  synchronized void right(String user, String address) {
    tries.remove(new Caller(user, address));
  }

  synchronized int size() {
    return tries.size();
  }

  private Tries recent(Caller caller) {
    Tries known = tries.getOrDefault(caller, NONE);
    return known.last().plus(DELAY).isAfter(clock.instant()) ? known : NONE;
  }
}
