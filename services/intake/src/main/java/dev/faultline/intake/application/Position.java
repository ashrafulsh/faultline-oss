package dev.faultline.intake.application;

import java.util.UUID;

public record Position(String name, UUID id) {

  public static final Position START = new Position("", new UUID(0, 0));
}
