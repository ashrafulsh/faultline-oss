package dev.faultline.platform.web;

import static dev.faultline.platformtest.TestIdentity.VELDMARK;
import static org.assertj.core.api.Assertions.assertThat;

import dev.faultline.platform.tenancy.ProbeServices;
import dev.faultline.platform.tenancy.TenantContext;
import dev.faultline.platformtest.TestIdentity;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureRestTestClient;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.web.servlet.client.EntityExchangeResult;
import org.springframework.test.web.servlet.client.RestTestClient;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@AutoConfigureRestTestClient
@ContextConfiguration(initializers = ProbeServices.class)
abstract class WritesTest {

  static final String NOTES = "/api/probe/v1/notes";
  static final TestIdentity PEOPLE = TestIdentity.shared();
  static final String SOMEBODY = PEOPLE.staff(VELDMARK, "noc_operator");

  @Autowired RestTestClient client;
  @Autowired JdbcClient database;
  @Autowired TransactionTemplate transaction;

  EntityExchangeResult<String> call(
      HttpMethod method,
      String path,
      String token,
      @Nullable String text,
      Consumer<HttpHeaders> headers) {
    var request =
        client
            .method(method)
            .uri(path)
            .headers(
                all -> {
                  all.setBearerAuth(token);
                  all.setContentType(MediaType.APPLICATION_JSON);
                  headers.accept(all);
                });
    return (text == null
            ? request
            : request.body(JsonMapper.shared().writeValueAsString(Map.of("text", text))))
        .exchange()
        .expectBody(String.class)
        .returnResult();
  }

  static void refused(EntityExchangeResult<String> answer, int status, String code) {
    assertThat(answer.getStatus().value()).as(answer.getResponseBody()).isEqualTo(status);
    assertThat(JsonMapper.shared().readTree(answer.getResponseBody()).get("code").asString())
        .isEqualTo(code);
  }

  long notes(UUID tenant, String text) {
    return in(
        tenant,
        () ->
            database
                .sql("select count(*) from probe_note where text = ?")
                .param(text)
                .query(Long.class)
                .single());
  }

  <T> T in(UUID tenant, Supplier<T> work) {
    return TenantContext.call(tenant, () -> transaction.execute(status -> work.get()));
  }

  static String fresh() {
    return UUID.randomUUID().toString();
  }
}
