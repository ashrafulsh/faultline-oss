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
import org.springframework.core.env.PropertySource;
import org.springframework.test.context.support.TestPropertySourceUtils;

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
            "faultline.spool.folder=" + spoolFolder(),
            "intake_syslog_certificate=" + SERVER.certificate(),
            "intake_syslog_key=" + SERVER.key())
        .applyTo(context);
    if (!isSetByTheTest(context, "faultline.fair-share.per-second")) {
      TestPropertyValues.of(
              "faultline.fair-share.per-second=100000",
              "faultline.fair-share.ves-per-second=100000",
              "faultline.fair-share.unregistered-per-second=100000")
          .applyTo(context);
    }
    super.initialize(context);
  }

  private static boolean isSetByTheTest(ConfigurableApplicationContext context, String name) {
    PropertySource<?> ofTheTest =
        context
            .getEnvironment()
            .getPropertySources()
            .get(TestPropertySourceUtils.INLINED_PROPERTIES_PROPERTY_SOURCE_NAME);
    return ofTheTest != null && ofTheTest.containsProperty(name);
  }

  private static Path spoolFolder() {
    try {
      return Files.createTempDirectory("spool");
    } catch (IOException full) {
      throw new UncheckedIOException(full);
    }
  }
}
