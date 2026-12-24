package dev.faultline.fault;

import dev.faultline.platformtest.HealthContract;
import org.springframework.test.context.ContextConfiguration;

@ContextConfiguration(initializers = FaultServices.class)
class HealthIT extends HealthContract {}
