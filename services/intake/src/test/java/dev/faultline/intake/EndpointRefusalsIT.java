package dev.faultline.intake;

import static org.assertj.core.api.Assertions.assertThat;

import dev.faultline.platformtest.EndpointRefusals;
import dev.faultline.platformtest.TestIdentity;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.client.RestTestClient;

@ContextConfiguration(initializers = IntakeServices.class)
@TestPropertySource(properties = "faultline.syslog.udp-port=0")
class EndpointRefusalsIT extends EndpointRefusals {

  @Autowired private RestTestClient client;

  @Test
  void serviceWithoutAListOfOperatorsOpensNothingToThem() {
    String token = TestIdentity.shared().staff(TestIdentity.VELDMARK, "noc_operator");

    assertThat(
            client
                .get()
                .uri("/api/intake/v1/anything")
                .headers(headers -> headers.setBearerAuth(token))
                .exchange()
                .expectBody()
                .returnResult()
                .getStatus()
                .value())
        .isEqualTo(403);
  }
}
