package dev.faultline.fault;

import static dev.faultline.platformtest.LocalService.KAFKA;
import static dev.faultline.platformtest.LocalService.POSTGRES;
import static dev.faultline.platformtest.LocalService.RABBITMQ;

import dev.faultline.platformtest.LocalServices;

public final class FaultServices extends LocalServices {

  public FaultServices() {
    super(POSTGRES, KAFKA, RABBITMQ);
  }
}
