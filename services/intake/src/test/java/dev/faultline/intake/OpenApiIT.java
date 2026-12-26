package dev.faultline.intake;

import dev.faultline.platformtest.OpenApiContract;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.TestPropertySource;

@ContextConfiguration(initializers = IntakeServices.class)
@TestPropertySource(properties = "server.address=0.0.0.0")
class OpenApiIT extends OpenApiContract {

  @Override
  protected String[] roles() {
    return new String[] {"tenant_admin"};
  }
}
