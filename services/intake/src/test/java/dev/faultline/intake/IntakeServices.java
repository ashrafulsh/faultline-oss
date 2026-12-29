package dev.faultline.intake;

import static dev.faultline.platformtest.LocalService.KAFKA;
import static dev.faultline.platformtest.LocalService.POSTGRES;

import dev.faultline.intake.domain.TestAuthority;
import dev.faultline.intake.domain.TestAuthority.Issued;
import dev.faultline.platformtest.LocalServices;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.springframework.boot.test.util.TestPropertyValues;
import org.springframework.context.ConfigurableApplicationContext;

public final class IntakeServices extends LocalServices {

  static final Issued SERVER =
      TestAuthority.named("Faultline").issue("/CN=intake", TestAuthority.SERVER_ONLY);

  public IntakeServices() {
    super(POSTGRES, KAFKA);
  }

  @Override
  public void initialize(ConfigurableApplicationContext context) {
    TestPropertyValues.of(
            "kek-1=" + "5a".repeat(32),
            "faultline.syslog.udp-port=0",
            "faultline.syslog.tls-port=0",
            "faultline.ves.port=0",
            "faultline.snmp.trap-port=0",
            "faultline.fair-share.per-second=100000",
            "faultline.fair-share.ves-per-second=100000",
            "faultline.fair-share.unregistered-per-second=100000",
            "faultline.spool.folder=" + spoolFolder(),
            "intake_syslog_certificate=" + SERVER.certificate(),
            "intake_syslog_key=" + SERVER.key())
        .applyTo(context);
    super.initialize(context);
  }

  private static Path spoolFolder() {
    try {
      return Files.createTempDirectory("spool");
    } catch (IOException full) {
      throw new UncheckedIOException(full);
    }
  }
}
