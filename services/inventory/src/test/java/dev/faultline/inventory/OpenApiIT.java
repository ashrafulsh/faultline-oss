package dev.faultline.inventory;

import dev.faultline.platformtest.OpenApiContract;
import org.junit.jupiter.api.DisplayName;
import org.springframework.test.context.ContextConfiguration;

@DisplayName("F05 T-07 the inventory API answers as its contract says")
@ContextConfiguration(initializers = InventoryServices.class)
class OpenApiIT extends OpenApiContract {

  @Override
  protected String[] roles() {
    return new String[] {"tenant_admin", "network_engineer"};
  }
}
