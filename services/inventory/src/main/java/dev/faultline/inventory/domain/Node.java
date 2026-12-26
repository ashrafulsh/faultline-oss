package dev.faultline.inventory.domain;

import java.util.UUID;

public record Node(Type type, UUID id, String name, String kind) {

  public enum Type {
    SERVICE,
    RESOURCE
  }

  public record Ref(Type type, UUID id) {}

  public Ref ref() {
    return new Ref(type, id);
  }
}
