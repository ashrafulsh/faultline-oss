package dev.faultline.gateway.adapter.session;

import java.net.URI;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("faultline.gateway")
record GatewaySettings(
    URI address,
    URI issuer,
    URI keycloak,
    String inventory,
    String clientSecret,
    String sessionKey,
    int loginsPerMinute) {

  @Override
  public String toString() {
    return "GatewaySettings[address=" + address + ", issuer=" + issuer + "]";
  }
}
