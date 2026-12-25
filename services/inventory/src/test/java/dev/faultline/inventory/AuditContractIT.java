package dev.faultline.inventory;

import dev.faultline.platformtest.OpenApiContract;
import org.springframework.test.context.ContextConfiguration;

@ContextConfiguration(initializers = InventoryServices.class)
class AuditContractIT extends OpenApiContract {

  @Override
  protected String name() {
    return "audit";
  }

  @Override
  protected String[] roles() {
    return new String[] {"auditor"};
  }
}
