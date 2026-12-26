package dev.faultline.intake;

import dev.faultline.platformtest.EndpointRefusals;
import org.springframework.test.context.ContextConfiguration;

@ContextConfiguration(initializers = IntakeServices.class)
class EndpointRefusalsIT extends EndpointRefusals {}
