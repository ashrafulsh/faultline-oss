package dev.faultline.gateway.adapter.session;

import static dev.faultline.platformtest.TestIdentity.OSTREL;
import static dev.faultline.platformtest.TestIdentity.VELDMARK;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.faultline.platform.tenancy.Tenant;
import dev.faultline.platform.tenancy.Tenant.Status;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.web.ErrorResponseException;

class TenantsTest {

  private static final Tenant OPEN =
      new Tenant(VELDMARK, "veldmark", "Veldmark Telecom", "Europe/Copenhagen", Status.ACTIVE);
  private static final Tenant CLOSED =
      new Tenant(OSTREL, "ostrel", "Ostrel Fiber", "Europe/Lisbon", Status.SUSPENDED);

  private final Tenants tenants = new Tenants(List.of(OPEN, CLOSED));

  @Test
  void activeTenantIsFound() {
    assertThat(tenants.active(VELDMARK.toString())).isEqualTo(OPEN);
  }

  @Test
  void suspendedAndUnknownTenantAreRefusedWithTheirOwnReason() {
    assertRefused(OSTREL.toString(), "tenant-suspended");
    assertRefused(UUID.randomUUID().toString(), "tenant-unknown");
    assertRefused("rubbish", "tenant-unknown");
  }

  private void assertRefused(String tenant, String code) {
    assertThatThrownBy(() -> tenants.active(tenant))
        .isInstanceOfSatisfying(
            ErrorResponseException.class,
            refusal -> {
              assertThat(refusal.getStatusCode().value()).isEqualTo(403);
              assertThat(refusal.getBody().getProperties()).containsEntry("code", code);
            });
  }
}
