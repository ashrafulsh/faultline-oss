package dev.faultline.fault;

import dev.faultline.platformtest.EndpointRefusals;
import org.springframework.test.context.ContextConfiguration;

@ContextConfiguration(initializers = FaultServices.class)
class EndpointRefusalsIT extends EndpointRefusals {}
