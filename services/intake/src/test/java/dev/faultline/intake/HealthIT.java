package dev.faultline.intake;

import dev.faultline.platformtest.HealthContract;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.TestPropertySource;

@ContextConfiguration(initializers = IntakeServices.class)
@TestPropertySource(properties = "faultline.syslog.udp-port=0")
class HealthIT extends HealthContract {}
