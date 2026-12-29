package dev.faultline.intake.domain;

import java.time.Instant;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

public record Loss(
    UUID tenant,
    UUID source,
    @Nullable UUID element,
    Instant minute,
    Reason reason,
    Instant from,
    Instant to,
    long count) {

  public enum Reason {
    QUEUE_FULL,
    LANE_LIMIT,
    SOCKET_DROP,
    SPOOL_FULL,
    SPOOL_CORRUPT,
    REFUSED_BY_KAFKA,
    RESTART_GAP
  }

  public Loss plus(Loss other) {
    return new Loss(
        tenant,
        source,
        element == null ? other.element : element,
        minute,
        reason,
        from.isBefore(other.from) ? from : other.from,
        to.isAfter(other.to) ? to : other.to,
        count + other.count);
  }
}
