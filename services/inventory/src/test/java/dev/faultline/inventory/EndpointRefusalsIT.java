package dev.faultline.inventory;

import dev.faultline.platformtest.EndpointRefusals;
import org.springframework.test.context.ContextConfiguration;

@ContextConfiguration(initializers = InventoryServices.class)
class EndpointRefusalsIT extends EndpointRefusals {}
