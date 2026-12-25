package dev.faultline.platform.tenancy;

import java.util.UUID;

public record Tenant(UUID id, String slug, String name, String zone, Status status) {

  public static final UUID PLATFORM = new UUID(0, 0);

  public enum Status {
    ACTIVE,
    SUSPENDED
  }
}
