package dev.faultline.platform.identity;

import dev.faultline.platformtest.LocalServices;
import dev.faultline.platformtest.TestIdentity;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureRestTestClient;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.web.servlet.client.RestTestClient;

@SpringBootTest(
    webEnvironment = WebEnvironment.RANDOM_PORT,
    properties = {
      "spring.config.location=classpath:platform.yaml,classpath:identity.yaml",
      "spring.application.name=doors",
      "spring.autoconfigure.exclude="
          + "org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration,"
          + "org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration,"
          + "dev.faultline.platform.tenancy.TenancyAutoConfiguration"
    })
@AutoConfigureRestTestClient
@ContextConfiguration(initializers = NoOperatorsTest.NoStores.class)
class NoOperatorsTest {

  static final class NoStores extends LocalServices {}

  @Autowired private RestTestClient client;

  @Test
  void serviceWithoutAListOfOperatorsOpensNothingToThem() {
    client
        .get()
        .uri("/probe/anybody")
        .headers(
            headers ->
                headers.setBearerAuth(
                    TestIdentity.shared().staff(TestIdentity.VELDMARK, "noc_operator")))
        .exchange()
        .expectStatus()
        .isForbidden();
  }
}
