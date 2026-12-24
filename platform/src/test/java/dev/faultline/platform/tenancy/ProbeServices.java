package dev.faultline.platform.tenancy;

import static dev.faultline.platformtest.LocalService.POSTGRES;

import dev.faultline.platformtest.LocalServices;

public final class ProbeServices extends LocalServices {

  public ProbeServices() {
    super(POSTGRES);
  }
}
