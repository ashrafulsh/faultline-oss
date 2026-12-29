package dev.faultline.intake.application;

public record SpoolPosition(long file, long offset) {
  public static final SpoolPosition START = new SpoolPosition(0, 0);
}
