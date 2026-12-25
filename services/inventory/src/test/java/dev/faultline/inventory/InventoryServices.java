package dev.faultline.inventory;

import static dev.faultline.platformtest.LocalService.KAFKA;
import static dev.faultline.platformtest.LocalService.POSTGRES;
import static dev.faultline.platformtest.LocalService.RABBITMQ;

import dev.faultline.platformtest.LocalServices;

public final class InventoryServices extends LocalServices {

  public InventoryServices() {
    super(POSTGRES, KAFKA, RABBITMQ);
  }
}
