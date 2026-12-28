package dev.faultline.intake;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.client.EntityExchangeResult;
import org.springframework.test.web.servlet.client.RestTestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

record Calls(RestTestClient client, String token) {

  static final String PROFILES = "/api/intake/v1/credential-profiles";
  static final String SOURCES = "/api/intake/v1/sources";
  static final String RANGES = "/api/intake/v1/tenant-source-ranges";
  static final String AUTHORITIES = "/api/intake/v1/tenant-cas";
  static final String OWNERS = "/api/intake/v1/engine-owners";
  static final JsonMapper JSON = JsonMapper.shared();

  record Answer(int status, @Nullable String tag, JsonNode body) {

    String code() {
      return body.path("code").asString();
    }
  }

  Answer get(String path) {
    return call(HttpMethod.GET, path, null, Map.of());
  }

  Answer post(String path, Object body) {
    return call(
        HttpMethod.POST, path, body, Map.of("Idempotency-Key", UUID.randomUUID().toString()));
  }

  Answer put(String path, String tag, Object body) {
    return change(HttpMethod.PUT, path, tag, body);
  }

  Answer delete(String path, String tag) {
    return change(HttpMethod.DELETE, path, tag, null);
  }

  JsonNode made(String path, Map<String, Object> wanted) {
    Answer answer = post(path, wanted);
    assertThat(answer.status()).as(answer.body().toString()).isEqualTo(201);
    return answer.body();
  }

  private Answer change(
      HttpMethod method, String path, @Nullable String tag, @Nullable Object body) {
    return call(method, path, body, tag == null ? Map.of() : Map.of("If-Match", tag));
  }

  Answer call(HttpMethod method, String path, @Nullable Object body, Map<String, String> headers) {
    var request =
        client
            .method(method)
            .uri(path)
            .headers(
                all -> {
                  all.setBearerAuth(token);
                  all.setContentType(MediaType.APPLICATION_JSON);
                  new HashMap<>(headers).forEach(all::set);
                });
    EntityExchangeResult<String> answer =
        (body == null ? request : request.body(JSON.writeValueAsString(body)))
            .exchange()
            .expectBody(String.class)
            .returnResult();
    String text = answer.getResponseBody();
    return new Answer(
        answer.getStatus().value(),
        answer.getResponseHeaders().getETag(),
        text == null ? JSON.nullNode() : JSON.readTree(text));
  }
}
