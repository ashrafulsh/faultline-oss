package dev.faultline.inventory;

import dev.faultline.platformtest.OpenApiContract;
import org.springframework.test.context.ContextConfiguration;

@ContextConfiguration(initializers = InventoryServices.class)
class OpenApiIT extends OpenApiContract {

  @Override
  protected String[] roles() {
    return new String[] {"tenant_admin", "network_engineer"};
  }
}
