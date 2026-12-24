package dev.faultline.fault;

import dev.faultline.platformtest.OpenApiContract;
import org.springframework.test.context.ContextConfiguration;

@ContextConfiguration(initializers = FaultServices.class)
class OpenApiIT extends OpenApiContract {}
