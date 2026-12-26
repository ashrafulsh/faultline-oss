package dev.faultline.inventory;

import static dev.faultline.platformtest.LocalService.KAFKA;
import static dev.faultline.platformtest.LocalService.POSTGRES;
import static dev.faultline.platformtest.LocalService.RABBITMQ;
import static dev.faultline.platformtest.LocalService.REDIS;

import dev.faultline.platformtest.LocalServices;

public final class InventoryServices extends LocalServices {

  public InventoryServices() {
    super(POSTGRES, KAFKA, RABBITMQ, REDIS);
  }
}
