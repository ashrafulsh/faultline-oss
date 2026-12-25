package dev.faultline.platform.messaging;

import dev.faultline.platform.tenancy.Tenant;
import dev.faultline.platform.tenancy.TenantDirectory;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.node.ObjectNode;

final class TenantListener implements EventConsumer {

  private record Changed(
      @Nullable UUID tenantId,
      @Nullable String slug,
      @Nullable String name,
      @Nullable String zone,
      Tenant.@Nullable Status status,
      @Nullable ObjectNode settings,
      @Nullable Integer version) {

    boolean isWhole() {
      return tenantId != null
          && slug != null
          && name != null
          && zone != null
          && status != null
          && settings != null
          && version != null;
    }
  }

  private final String service;
  private final TenantDirectory tenants;

  TenantListener(String service, TenantDirectory tenants) {
    this.service = service;
    this.tenants = tenants;
  }

  @Override
  public String group() {
    return service + "-tenants";
  }

  @Override
  public String topic() {
    return "inventory.tenant-changed.v1";
  }

  @Override
  public void handle(List<Message> messages) {
    Changed newest =
        messages.stream()
            .map(TenantListener::read)
            .max(Comparator.comparing(Changed::version))
            .orElseThrow();
    tenants.learn(
        new Tenant(newest.tenantId(), newest.slug(), newest.name(), newest.zone(), newest.status()),
        newest.settings().toString(),
        newest.version());
  }

  private static Changed read(Message message) {
    Changed changed = message.as(Changed.class);
    if (!changed.isWhole()) {
      throw new MessageRefused("not-storable", null);
    }
    if (!message.tenantId().equals(changed.tenantId())) {
      throw new MessageRefused(Headers.BAD_TENANT, null);
    }
    return changed;
  }
}
