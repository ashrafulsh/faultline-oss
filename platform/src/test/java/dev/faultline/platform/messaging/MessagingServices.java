package dev.faultline.platform.messaging;

import static dev.faultline.platformtest.LocalService.KAFKA;
import static dev.faultline.platformtest.LocalService.POSTGRES;
import static dev.faultline.platformtest.LocalService.RABBITMQ;

import dev.faultline.platformtest.LocalServices;

final class MessagingServices extends LocalServices {

  MessagingServices() {
    super(POSTGRES, KAFKA, RABBITMQ);
  }
}
