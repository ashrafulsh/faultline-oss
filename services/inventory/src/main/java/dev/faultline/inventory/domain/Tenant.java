package dev.faultline.inventory.domain;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

public record Tenant(
    UUID id,
    String slug,
    String name,
    String zone,
    Status status,
    Map<String, Object> settings,
    int version,
    Instant createdAt) {

  public enum Status {
    ACTIVE,
    SUSPENDED
  }
}
