package dev.faultline.gateway;

import static dev.faultline.platformtest.LocalService.REDIS;

import dev.faultline.platformtest.LocalKeycloak;
import dev.faultline.platformtest.LocalServices;
import java.util.UUID;
import org.springframework.boot.test.util.TestPropertyValues;
import org.springframework.context.ConfigurableApplicationContext;

public final class GatewayServices extends LocalServices {

  public GatewayServices() {
    super(REDIS);
  }

  @Override
  public void initialize(ConfigurableApplicationContext context) {
    super.initialize(context);
    TestPropertyValues.of(
            "server.port=" + LocalKeycloak.GATEWAY_PORT,
            "GATEWAY_ADDRESS=" + LocalKeycloak.gatewayAddress(),
            "KEYCLOAK_ADDRESS=" + LocalKeycloak.address(),
            "IDENTITY_ISSUER=" + LocalKeycloak.issuer(),
            "keycloak_gateway_client=" + LocalKeycloak.GATEWAY_SECRET,
            "gateway_session_key=" + UUID.randomUUID())
        .applyTo(context);
  }
}
