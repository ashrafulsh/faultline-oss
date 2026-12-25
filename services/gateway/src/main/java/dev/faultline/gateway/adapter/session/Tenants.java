package dev.faultline.gateway.adapter.session;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import dev.faultline.platform.web.Problems;
import java.time.Duration;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.ErrorResponseException;
import org.springframework.web.client.HttpClientErrorException.Forbidden;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

class Tenants {

  private static final Logger LOG = LoggerFactory.getLogger(Tenants.class);
  private static final Duration PATIENCE = Duration.ofSeconds(2);

  private final Map<String, Operator> answered = new ConcurrentHashMap<>();
  private final RestClient inventory;

  Tenants(RestClient inventory) {
    this.inventory = inventory;
  }

  @JsonIgnoreProperties(ignoreUnknown = true)
  record Operator(UUID id, String slug, String name, String zone) {}

  static RestClient at(String inventory, RestClient.Builder clients) {
    JdkClientHttpRequestFactory requests =
        new JdkClientHttpRequestFactory(
            java.net.http.HttpClient.newBuilder().connectTimeout(PATIENCE).build());
    requests.setReadTimeout(PATIENCE);
    return clients.requestFactory(requests).baseUrl(inventory).build();
  }

  Operator of(String tenant, String authorization) {
    try {
      Operator operator =
          Objects.requireNonNull(
              inventory
                  .get()
                  .uri("/api/inventory/v1/tenant")
                  .header(HttpHeaders.AUTHORIZATION, authorization)
                  .retrieve()
                  .body(Operator.class));
      answered.put(tenant, operator);
      return operator;
    } catch (Forbidden refused) {
      answered.remove(tenant);
      throw passedOn(refused.getResponseBodyAs(ProblemDetail.class));
    } catch (RestClientException away) {
      Operator known = answered.get(tenant);
      LOG.warn("inventory does not answer: {}", away.getClass().getSimpleName());
      if (known == null) {
        throw Problems.refusal(
            HttpStatus.SERVICE_UNAVAILABLE,
            "service-unavailable",
            "This part of Faultline does not answer. Try again in a moment.");
      }
      return known;
    }
  }

  private static ErrorResponseException passedOn(@Nullable ProblemDetail reason) {
    ProblemDetail problem =
        Objects.requireNonNullElseGet(
            reason,
            () -> Problems.of(HttpStatus.FORBIDDEN, "forbidden", "This login has no access."));
    return new ErrorResponseException(HttpStatus.FORBIDDEN, problem, null);
  }
}
