package dev.faultline.intake;

import static dev.faultline.platformtest.LocalService.KAFKA;

import dev.faultline.platformtest.LocalServices;

public final class IntakeServices extends LocalServices {

  public IntakeServices() {
    super(KAFKA);
  }
}
