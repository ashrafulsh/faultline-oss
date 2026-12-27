package dev.faultline.intake.domain;

public record LocalKeys(byte[] auth, byte[] privacy) {

  @Override
  public String toString() {
    return "LocalKeys[***]";
  }
}
