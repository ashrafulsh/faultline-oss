package dev.faultline.gateway.adapter.session;

import static dev.faultline.platformtest.TestIdentity.OSTREL;
import static dev.faultline.platformtest.TestIdentity.VELDMARK;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withException;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import dev.faultline.gateway.adapter.session.Tenants.Operator;
import java.io.IOException;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.client.ResponseCreator;
import org.springframework.web.ErrorResponseException;
import org.springframework.web.client.RestClient;

class TenantsTest {

  private static final Operator OPEN =
      new Operator(VELDMARK, "veldmark", "Veldmark Telecom", "Europe/Copenhagen");
  private static final ResponseCreator FOUND =
      withSuccess(
          """
          {"id": "%s", "slug": "veldmark", "name": "Veldmark Telecom",
           "zone": "Europe/Copenhagen", "status": "ACTIVE", "version": 1}
          """
              .formatted(VELDMARK),
          MediaType.APPLICATION_JSON);

  private final RestClient.Builder clients = RestClient.builder();
  private final MockRestServiceServer inventory = MockRestServiceServer.bindTo(clients).build();
  private final Tenants tenants = new Tenants(clients.build());

  @Test
  void activeTenantIsFound() {
    answers(FOUND);

    assertThat(tenants.of(VELDMARK.toString(), "Bearer mine")).isEqualTo(OPEN);
    inventory.verify();
  }

  @Test
  void suspendedAndUnknownTenantAreRefusedWithTheirOwnReason() {
    assertRefused(OSTREL.toString(), "tenant-suspended");
    assertRefused(UUID.randomUUID().toString(), "tenant-unknown");
    assertRefused("rubbish", "tenant-unknown");
  }

  @Test
  void theLastAnswerIsGoodWhileInventoryIsAway() {
    answers(FOUND);
    tenants.of(VELDMARK.toString(), "Bearer mine");

    answers(withException(new IOException("refused")));
    assertThat(tenants.of(VELDMARK.toString(), "Bearer mine")).isEqualTo(OPEN);
    answers(withStatus(HttpStatus.SERVICE_UNAVAILABLE));
    assertThat(tenants.of(VELDMARK.toString(), "Bearer mine")).isEqualTo(OPEN);
    answers(withException(new IOException("refused")));
    assertAway(OSTREL.toString());
  }

  @Test
  void aSuspendedTenantIsNotRememberedAsOpen() {
    answers(FOUND);
    tenants.of(VELDMARK.toString(), "Bearer mine");
    assertRefused(VELDMARK.toString(), "tenant-suspended");

    answers(withException(new IOException("refused")));
    assertAway(VELDMARK.toString());
  }

  private void answers(ResponseCreator answer) {
    inventory.reset();
    inventory
        .expect(requestTo("/api/inventory/v1/tenant"))
        .andExpect(header("Authorization", "Bearer mine"))
        .andRespond(answer);
  }

  private void assertRefused(String tenant, String code) {
    answers(
        withStatus(HttpStatus.FORBIDDEN)
            .contentType(MediaType.APPLICATION_PROBLEM_JSON)
            .body("{\"status\": 403, \"detail\": \"Not now.\", \"code\": \"" + code + "\"}"));
    assertProblem(tenant, 403, code);
  }

  private void assertAway(String tenant) {
    assertProblem(tenant, 503, "service-unavailable");
  }

  private void assertProblem(String tenant, int status, String code) {
    assertThatThrownBy(() -> tenants.of(tenant, "Bearer mine"))
        .isInstanceOfSatisfying(
            ErrorResponseException.class,
            refusal -> {
              assertThat(refusal.getStatusCode().value()).isEqualTo(status);
              assertThat(refusal.getBody().getProperties()).containsEntry("code", code);
            });
  }
}
