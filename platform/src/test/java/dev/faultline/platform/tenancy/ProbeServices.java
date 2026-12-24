package dev.faultline.platform.tenancy;

import static dev.faultline.platformtest.LocalService.POSTGRES;

import dev.faultline.platformtest.LocalServices;

final class ProbeServices extends LocalServices {

  ProbeServices() {
    super(POSTGRES);
  }
}
