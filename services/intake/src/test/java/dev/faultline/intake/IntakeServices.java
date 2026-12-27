package dev.faultline.intake;

import static dev.faultline.platformtest.LocalService.KAFKA;
import static dev.faultline.platformtest.LocalService.POSTGRES;

import dev.faultline.platformtest.LocalServices;
import org.springframework.boot.test.util.TestPropertyValues;
import org.springframework.context.ConfigurableApplicationContext;

public final class IntakeServices extends LocalServices {

  public IntakeServices() {
    super(POSTGRES, KAFKA);
  }

  @Override
  public void initialize(ConfigurableApplicationContext context) {
    TestPropertyValues.of(
            "kek-1=" + "5a".repeat(32), "faultline.syslog.udp-port=0", "faultline.snmp.trap-port=0")
        .applyTo(context);
    super.initialize(context);
  }
}
