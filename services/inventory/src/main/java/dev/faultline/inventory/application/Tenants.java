package dev.faultline.inventory.application;

import dev.faultline.inventory.domain.NewTenant;
import dev.faultline.inventory.domain.Tenant;
import dev.faultline.inventory.domain.Tenant.Status;
import dev.faultline.platform.Uuid7;
import dev.faultline.platform.messaging.Event;
import dev.faultline.platform.messaging.Outbox;
import dev.faultline.platform.tenancy.TenantDirectory;
import dev.faultline.platform.tenancy.TenantSwitch;
import dev.faultline.platform.web.Problems;
import dev.faultline.platform.web.Versions;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

@Service
@Transactional
public class Tenants {

  private static final String TOPIC = "inventory.tenant-changed.v1";

  private final TenantStore store;
  private final TenantSwitch tenants;
  private final TenantDirectory directory;
  private final Outbox outbox;
  private final JsonMapper json;
  private final Clock clock;

  Tenants(
      TenantStore store,
      TenantSwitch tenants,
      TenantDirectory directory,
      Outbox outbox,
      JsonMapper json,
      Clock clock) {
    this.store = store;
    this.tenants = tenants;
    this.directory = directory;
    this.outbox = outbox;
    this.json = json;
    this.clock = clock;
  }

  record Changed(
      UUID tenantId,
      String slug,
      String name,
      String zone,
      Status status,
      Map<String, Object> settings,
      int version) {}

  @Transactional(readOnly = true)
  public List<Tenant> after(String slug, int most) {
    return store.after(slug, most);
  }

  @Transactional(readOnly = true)
  public Tenant get(UUID id) {
    return store.find(id).orElseThrow(Tenants::unknown);
  }

  public Tenant create(NewTenant wanted) {
    Instant now = now();
    Tenant tenant = made(Uuid7.at(now), wanted, Status.ACTIVE, now);
    if (!store.add(tenant)) {
      throw Problems.refusal(
          HttpStatus.CONFLICT,
          "slug-taken",
          "Another operator has the short name " + wanted.slug());
    }
    announce(tenant, now);
    return tenant;
  }

  public void keep(UUID id, NewTenant wanted, Status status) {
    Instant now = now();
    Tenant tenant = made(id, wanted, status, now);
    if (store.add(tenant)) {
      announce(tenant, now);
    }
  }

  public Tenant changeStatus(UUID id, int version, Status status) {
    Instant now = now();
    return changed(id, store.changeStatus(id, version, status, now), now);
  }

  public Tenant changeSettings(UUID id, int version, Map<String, Object> settings) {
    Instant now = now();
    return changed(id, store.changeSettings(id, version, settings, now), now);
  }

  private Instant now() {
    return clock.instant().truncatedTo(ChronoUnit.MICROS);
  }

  private Tenant changed(UUID id, Optional<Tenant> changed, Instant now) {
    Tenant tenant =
        changed.orElseThrow(
            () -> store.find(id).isPresent() ? Versions.changedMeanwhile() : unknown());
    announce(tenant, now);
    return tenant;
  }

  private void announce(Tenant tenant, Instant now) {
    directory.learn(
        new dev.faultline.platform.tenancy.Tenant(
            tenant.id(),
            tenant.slug(),
            tenant.name(),
            tenant.zone(),
            dev.faultline.platform.tenancy.Tenant.Status.valueOf(tenant.status().name())),
        json.writeValueAsString(tenant.settings()),
        tenant.version());
    Changed state =
        new Changed(
            tenant.id(),
            tenant.slug(),
            tenant.name(),
            tenant.zone(),
            tenant.status(),
            tenant.settings(),
            tenant.version());
    Event event = new Event(TOPIC, tenant.id().toString(), "tenant-changed", 1, now, state);
    tenants.call(tenant.id(), () -> outbox.add(List.of(event)));
  }

  private static Tenant made(UUID id, NewTenant wanted, Status status, Instant now) {
    return new Tenant(id, wanted.slug(), wanted.name(), wanted.zone(), status, Map.of(), 1, now);
  }

  private static RuntimeException unknown() {
    return Problems.refusal(
        HttpStatus.NOT_FOUND, "tenant-not-found", "There is no operator with this id.");
  }
}
