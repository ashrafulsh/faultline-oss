package dev.faultline.inventory;

import dev.faultline.platformtest.HealthContract;
import org.springframework.test.context.ContextConfiguration;

@ContextConfiguration(initializers = InventoryServices.class)
class HealthIT extends HealthContract {}
