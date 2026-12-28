package dev.faultline.intake.application;

import dev.faultline.intake.domain.Binding;
import dev.faultline.intake.domain.EventSource;
import dev.faultline.intake.domain.Rejection;
import dev.faultline.intake.domain.Sender;
import java.time.Clock;
import java.time.Instant;
import java.util.Comparator;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;

@Component
public class SourceTraffic {

  public record Rejected(Instant at, Rejection reason) {}

  public record Latest(
      @Nullable Instant event,
      int eventsPerMinute,
      @Nullable Rejected rejected,
      boolean isClockSuspect) {}

  private static final int MINUTE = 60;
  private static final Counted NOTHING = new Counted(null, 0, 0, 0, null);

  private record Counted(
      @Nullable Instant event, long minute, int now, int before, @Nullable Rejected rejected) {

    Counted in(long wanted) {
      return wanted == minute
          ? this
          : new Counted(event, wanted, 0, wanted == minute + 1 ? now : 0, rejected);
    }
  }

  private final RejectionWatch watch;
  private final Accounts accounts;
  private final Clock clock;
  private final Map<UUID, Counted> perSource = new ConcurrentHashMap<>();

  SourceTraffic(RejectionWatch watch, Accounts accounts, Clock clock) {
    this.watch = watch;
    this.accounts = accounts;
    this.clock = clock;
  }

  void heard(UUID source) {
    Instant at = clock.instant();
    perSource.compute(
        source,
        (id, known) -> {
          Counted counted = orNothing(known).in(minute(at));
          return new Counted(
              at, counted.minute(), counted.now() + 1, counted.before(), counted.rejected());
        });
  }

  void rejected(@Nullable Sender sender, Rejection reason) {
    accounts.rejected(sender);
    if (sender == null) {
      return;
    }
    watch.rejected(sender, reason);
    Rejected rejected = new Rejected(clock.instant(), reason);
    perSource.compute(
        sender.source(),
        (id, known) -> {
          Counted counted = orNothing(known);
          return new Counted(
              counted.event(), counted.minute(), counted.now(), counted.before(), rejected);
        });
  }

  void forgetRejections(UUID source) {
    watch.forget(source);
    perSource.computeIfPresent(
        source,
        (id, known) ->
            new Counted(known.event(), known.minute(), known.now(), known.before(), null));
  }

  public Latest of(EventSource source) {
    Instant at = clock.instant();
    Counted counted = orNothing(perSource.get(source.id())).in(minute(at));
    double rest = 1 - (double) Math.floorMod(at.getEpochSecond(), MINUTE) / MINUTE;
    return new Latest(
        Stream.concat(
                Stream.ofNullable(counted.event()),
                source.bindings().stream().map(Binding::seenAt).filter(Objects::nonNull))
            .max(Comparator.naturalOrder())
            .orElse(null),
        counted.now() + (int) Math.round(counted.before() * rest),
        counted.rejected(),
        watch.isSuspect(source.id(), Rejection.NOT_IN_WINDOW));
  }

  private static Counted orNothing(@Nullable Counted known) {
    return known == null ? NOTHING : known;
  }

  private static long minute(Instant at) {
    return Math.floorDiv(at.getEpochSecond(), MINUTE);
  }
}
