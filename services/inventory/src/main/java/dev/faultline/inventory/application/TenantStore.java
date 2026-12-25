package dev.faultline.inventory.application;

import dev.faultline.inventory.domain.Tenant;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

public interface TenantStore {

  boolean add(Tenant tenant);

  Optional<Tenant> find(UUID id);

  List<Tenant> after(String slug, int most);

  Optional<Tenant> changeStatus(UUID id, int version, Tenant.Status status, Instant now);

  Optional<Tenant> changeSettings(UUID id, int version, Map<String, Object> settings, Instant now);
}
