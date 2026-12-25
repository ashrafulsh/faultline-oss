package dev.faultline.inventory.domain;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

public record Resource(
    UUID id,
    Plan plan,
    Place place,
    Map<String, Object> observed,
    Instant observedAt,
    int version,
    Instant createdAt,
    Instant updatedAt,
    Instant removedAt) {

  public boolean isRemoved() {
    return plan.lifecycle() == Lifecycle.REMOVED;
  }
}
