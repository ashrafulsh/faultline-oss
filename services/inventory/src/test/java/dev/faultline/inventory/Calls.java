package dev.faultline.inventory;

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

  static final String TENANTS = "/api/inventory/v1/tenants";
  static final String SETTINGS = "/api/inventory/v1/tenant-settings";
  static final String RESOURCES = "/api/inventory/v1/resources";
  static final String RELATIONS = "/api/inventory/v1/relations";
  static final String SERVICES = "/api/inventory/v1/services";
  static final JsonMapper JSON = JsonMapper.shared();

  record Answer(int status, @Nullable String tag, JsonNode body) {

    String code() {
      return body.path("code").asString();
    }
  }

  Answer get(String path) {
    return call(HttpMethod.GET, path, null, Map.of());
  }

  Answer create(String slug) {
    return create(
        UUID.randomUUID().toString(),
        Map.of("slug", slug, "name", "Demo Three", "zone", "Europe/Copenhagen"));
  }

  Answer create(String key, Map<String, Object> body) {
    return call(HttpMethod.POST, TENANTS, body, Map.of("Idempotency-Key", key));
  }

  Answer status(String id, @Nullable String tag, String status) {
    return change(HttpMethod.PATCH, TENANTS + "/" + id, tag, Map.of("status", status));
  }

  Answer settings(@Nullable String tag, Map<String, Object> settings) {
    return change(HttpMethod.PUT, SETTINGS, tag, Map.of("settings", settings));
  }

  Answer post(String path, Object body) {
    return call(
        HttpMethod.POST, path, body, Map.of("Idempotency-Key", UUID.randomUUID().toString()));
  }

  Answer patch(String path, String tag, Object body) {
    return change(HttpMethod.PATCH, path, tag, body);
  }

  Answer put(String path, String tag, Object body) {
    return change(HttpMethod.PUT, path, tag, body);
  }

  Answer delete(String path, String tag) {
    return change(HttpMethod.DELETE, path, tag, null);
  }

  JsonNode made(Map<String, Object> resource) {
    Answer answer = post(RESOURCES, resource);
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
