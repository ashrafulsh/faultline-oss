package dev.faultline.platform.identity;

import dev.faultline.platform.tenancy.ProbeServices;
import dev.faultline.platformtest.TestIdentity;
import org.junit.jupiter.api.RepeatedTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureRestTestClient;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.web.servlet.client.RestTestClient;

@SpringBootTest(
    webEnvironment = WebEnvironment.RANDOM_PORT,
    properties = "faultline.identity.keys=http://127.0.0.1:9/keys")
@AutoConfigureRestTestClient
@ContextConfiguration(initializers = ProbeServices.class)
class KeysAwayIT {

  @Autowired private RestTestClient client;

  @RepeatedTest(5)
  void tokenThatCannotBeCheckedIsAnOutageAndNotARefusal() {
    client
        .get()
        .uri("/probe/anybody")
        .headers(
            headers ->
                headers.setBearerAuth(
                    TestIdentity.shared().staff(TestIdentity.VELDMARK, "noc_operator")))
        .exchange()
        .expectStatus()
        .isEqualTo(503)
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("sign-in-unavailable");
  }
}
