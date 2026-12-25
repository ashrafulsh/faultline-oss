package dev.faultline.inventory.adapter.in.web;

import dev.faultline.inventory.adapter.in.web.generated.NewTenant;
import dev.faultline.inventory.adapter.in.web.generated.Tenant;
import dev.faultline.inventory.adapter.in.web.generated.TenantPage;
import dev.faultline.inventory.adapter.in.web.generated.TenantStatus;
import dev.faultline.inventory.adapter.in.web.generated.TenantStatusChange;
import dev.faultline.inventory.adapter.in.web.generated.TenantsApi;
import dev.faultline.inventory.adapter.in.web.generated.Zones;
import dev.faultline.inventory.application.Tenants;
import dev.faultline.inventory.domain.Tenant.Status;
import dev.faultline.platform.identity.Permission;
import dev.faultline.platform.identity.PlatformEndpoint;
import dev.faultline.platform.identity.RequiresPermission;
import dev.faultline.platform.identity.SignedInIsEnough;
import dev.faultline.platform.tenancy.TenantContext;
import dev.faultline.platform.web.Problems;
import dev.faultline.platform.web.Problems.FieldError;
import dev.faultline.platform.web.Versions;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RestController;

@RestController
class TenantController implements TenantsApi {

  private static final int MOST = 200;

  private final Tenants tenants;

  TenantController(Tenants tenants) {
    this.tenants = tenants;
  }

  @Override
  @PlatformEndpoint
  @RequiresPermission(Permission.TENANT_MANAGE)
  public ResponseEntity<TenantPage> listTenants(Integer limit, @Nullable String cursor) {
    if (limit < 1 || limit > MOST) {
      throw Problems.invalid("/limit", "limit must be between 1 and " + MOST);
    }
    List<Tenant> found =
        tenants.after(after(cursor), limit + 1).stream().map(TenantController::shown).toList();
    boolean isLast = found.size() <= limit;
    List<Tenant> page = isLast ? found : found.subList(0, limit);
    return ResponseEntity.ok(
        new TenantPage(page, isLast ? null : cursorAt(page.getLast().getSlug())));
  }

  private static String cursorAt(String slug) {
    return Base64.getUrlEncoder()
        .withoutPadding()
        .encodeToString(slug.getBytes(StandardCharsets.US_ASCII));
  }

  private static String after(@Nullable String cursor) {
    if (cursor == null) {
      return "";
    }
    try {
      String slug = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.US_ASCII);
      if (cursorAt(slug).equals(cursor) && slug.matches("[a-z][a-z0-9-]{2,30}")) {
        return slug;
      }
    } catch (IllegalArgumentException unreadable) {
      throw noCursor();
    }
    throw noCursor();
  }

  private static RuntimeException noCursor() {
    return Problems.invalid("/cursor", "cursor must be the nextCursor of the page before");
  }

  @Override
  @PlatformEndpoint
  @RequiresPermission(Permission.TENANT_MANAGE)
  public ResponseEntity<Tenant> createTenant(String idempotencyKey, NewTenant body) {
    var wanted =
        dev.faultline.inventory.domain.NewTenant.of(body.getSlug(), body.getName(), body.getZone());
    List<FieldError> faults =
        wanted.faults().entrySet().stream()
            .map(fault -> new FieldError("/" + fault.getKey(), fault.getValue()))
            .toList();
    if (!faults.isEmpty()) {
      throw Problems.invalid(faults);
    }
    return answer(HttpStatus.CREATED, tenants.create(wanted));
  }

  @Override
  @PlatformEndpoint
  @RequiresPermission(Permission.TENANT_MANAGE)
  public ResponseEntity<Tenant> changeTenantStatus(
      UUID id, String ifMatch, TenantStatusChange body) {
    if (body.getStatus() == null) {
      throw Problems.invalid("/status", "status must be ACTIVE or SUSPENDED");
    }
    return answer(
        HttpStatus.OK,
        tenants.changeStatus(
            id, Versions.wanted(ifMatch), Status.valueOf(body.getStatus().name())));
  }

  @Override
  @PlatformEndpoint
  @RequiresPermission(Permission.TENANT_MANAGE)
  public ResponseEntity<Zones> listZones() {
    return ResponseEntity.ok(new Zones(dev.faultline.inventory.domain.Zones.all()));
  }

  @Override
  @SignedInIsEnough
  public ResponseEntity<Tenant> getOwnTenant() {
    return ResponseEntity.ok(shown(tenants.get(TenantContext.current().orElseThrow())));
  }

  private static ResponseEntity<Tenant> answer(
      HttpStatus status, dev.faultline.inventory.domain.Tenant tenant) {
    return ResponseEntity.status(status).eTag(Versions.tag(tenant.version())).body(shown(tenant));
  }

  private static Tenant shown(dev.faultline.inventory.domain.Tenant tenant) {
    return new Tenant(
        tenant.id(),
        tenant.slug(),
        tenant.name(),
        tenant.zone(),
        TenantStatus.valueOf(tenant.status().name()),
        tenant.version(),
        tenant.createdAt());
  }
}
