package dev.faultline.platform.identity;

import dev.faultline.platform.tenancy.ProbeServices;
import dev.faultline.platformtest.TestIdentity;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureRestTestClient;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.client.RestTestClient;

@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@AutoConfigureRestTestClient
@ContextConfiguration(initializers = ProbeServices.class)
class KeyRotationIT {

  private static final TestIdentity OWN = TestIdentity.start();

  @Autowired private RestTestClient client;

  @DynamicPropertySource
  static void ownKeys(DynamicPropertyRegistry settings) {
    settings.add("faultline.identity.issuer", OWN::issuer);
    settings.add("faultline.identity.keys", OWN::keysAddress);
  }

  @Test
  void f02T03_newSigningKeyWorksAtOnceAndTheOldTokenUntilItEnds() {
    String old = OWN.staff(TestIdentity.VELDMARK, "noc_operator");
    opens(old);

    OWN.rotateKey();

    opens(OWN.staff(TestIdentity.VELDMARK, "noc_operator"));
    opens(old);
  }

  private void opens(String token) {
    client
        .get()
        .uri("/probe/anybody")
        .headers(headers -> headers.setBearerAuth(token))
        .exchange()
        .expectStatus()
        .isOk();
  }
}
