package dev.faultline.intake;

import dev.faultline.platformtest.OpenApiContract;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.TestPropertySource;

@ContextConfiguration(initializers = IntakeServices.class)
@TestPropertySource(properties = "server.address=0.0.0.0")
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
