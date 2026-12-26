package dev.faultline.inventory.adapter.in.web;

import dev.faultline.inventory.adapter.in.web.generated.ElementRole;
import dev.faultline.inventory.adapter.in.web.generated.Management;
import dev.faultline.inventory.adapter.in.web.generated.Resource;
import dev.faultline.inventory.adapter.in.web.generated.ResourceKind;
import dev.faultline.inventory.adapter.in.web.generated.ResourcePage;
import dev.faultline.inventory.adapter.in.web.generated.ResourceState;
import dev.faultline.inventory.adapter.in.web.generated.ResourceStatePage;
import dev.faultline.inventory.adapter.in.web.generated.ResourcesApi;
import dev.faultline.inventory.application.ResourceStore.Filter;
import dev.faultline.inventory.application.ResourceStore.Past;
import dev.faultline.inventory.application.ResourceStore.Position;
import dev.faultline.inventory.application.Resources;
import dev.faultline.inventory.application.Resources.Wish;
import dev.faultline.inventory.domain.Kind;
import dev.faultline.inventory.domain.Lifecycle;
import dev.faultline.inventory.domain.Place;
import dev.faultline.inventory.domain.Plan;
import dev.faultline.inventory.domain.Role;
import dev.faultline.platform.identity.Permission;
import dev.faultline.platform.identity.RequiresPermission;
import dev.faultline.platform.web.Pages;
import dev.faultline.platform.web.Problems;
import dev.faultline.platform.web.Versions;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

@RestController
class ResourceController implements ResourcesApi {

  private final Resources resources;

  ResourceController(Resources resources) {
    this.resources = resources;
  }

  @Override
  @RequiresPermission(Permission.INVENTORY_READ)
  public ResponseEntity<ResourcePage> listResources(
      @Nullable String kind,
      @Nullable String role,
      @Nullable String lifecycle,
      @Nullable String site,
      @Nullable String name,
      Integer limit,
      @Nullable String cursor) {
    if (name != null && !Plan.isName(name)) {
      throw Problems.invalid("/name", "name must be the beginning of a name");
    }
    Filter filter =
        new Filter(
            kind == null ? null : ResourceFields.oneOf(Kind.class, "/kind", kind),
            role == null ? null : ResourceFields.oneOf(Role.class, "/role", role),
            lifecycle == null ? null : wanted(lifecycle),
            site == null ? null : ResourceFields.idOf(site, "/site"),
            null,
            name == null ? "" : name);
    return page(resources.page(filter, after(cursor), Pages.oneMoreThan(limit)), limit);
  }

  private static Lifecycle wanted(String lifecycle) {
    return Lifecycle.of(lifecycle)
        .orElseThrow(() -> Problems.invalid("/lifecycle", "must be one of the values in the list"));
  }

  @Override
  @RequiresPermission(Permission.INVENTORY_READ)
  public ResponseEntity<ResourcePage> listChildren(
      UUID id, Integer limit, @Nullable String cursor) {
    return page(resources.children(id, after(cursor), Pages.oneMoreThan(limit)), limit);
  }

  private static Position after(@Nullable String cursor) {
    return Pages.after(cursor, Position.START, Places::position);
  }

  private static ResponseEntity<ResourcePage> page(
      List<dev.faultline.inventory.domain.Resource> found, int limit) {
    Pages<dev.faultline.inventory.domain.Resource> page =
        Pages.of(found, limit, last -> Pages.placeOf(last.plan().name(), last.id()));
    return ResponseEntity.ok(
        new ResourcePage(
            page.items().stream().map(ResourceController::shown).toList(), page.nextCursor()));
  }

  @Override
  @RequiresPermission(Permission.INVENTORY_WRITE)
  public ResponseEntity<Resource> createResource(String idempotencyKey, JsonNode body) {
    ResourceFields fields = new ResourceFields(body);
    return answer(
        HttpStatus.CREATED, resources.create(fields.made(), fields.parent().orElse(null)));
  }

  @Override
  @RequiresPermission(Permission.INVENTORY_READ)
  public ResponseEntity<Resource> getResource(UUID id, @Nullable String asOf) {
    Instant moment = Places.moment(asOf);
    return moment == null
        ? answer(HttpStatus.OK, resources.get(id))
        : ResponseEntity.ok(shown(resources.getAt(id, moment)));
  }

  @Override
  @RequiresPermission(Permission.INVENTORY_WRITE)
  public ResponseEntity<Resource> changeResource(String ifMatch, UUID id, JsonNode body) {
    ResourceFields fields = new ResourceFields(body);
    return answer(
        HttpStatus.OK,
        resources.change(id, Versions.wanted(ifMatch), new Wish(fields::change, fields.parent())));
  }

  @Override
  @RequiresPermission(Permission.INVENTORY_WRITE)
  public ResponseEntity<Void> removeResource(String ifMatch, UUID id) {
    resources.remove(id, Versions.wanted(ifMatch));
    return ResponseEntity.noContent().build();
  }

  @Override
  @RequiresPermission(Permission.INVENTORY_READ)
  public ResponseEntity<ResourceStatePage> listResourceHistory(
      UUID id, Integer limit, @Nullable String cursor) {
    Pages<Past> page =
        Pages.of(
            resources.history(
                id,
                Pages.after(cursor, Integer.MAX_VALUE, Integer::valueOf),
                Pages.oneMoreThan(limit)),
            limit,
            last -> Integer.toString(last.resource().version()));
    return ResponseEntity.ok(
        new ResourceStatePage(
            page.items().stream()
                .map(
                    past ->
                        new ResourceState(
                            shown(past.resource()),
                            past.validFrom(),
                            past.validTo(),
                            past.actorName()))
                .toList(),
            page.nextCursor()));
  }

  private static ResponseEntity<Resource> answer(
      HttpStatus status, dev.faultline.inventory.domain.Resource resource) {
    return ResponseEntity.status(status)
        .eTag(Versions.tag(resource.version()))
        .body(shown(resource));
  }

  private static Resource shown(dev.faultline.inventory.domain.Resource resource) {
    Plan plan = resource.plan();
    Place place = resource.place();
    return new Resource(
        resource.id(),
        ResourceKind.valueOf(plan.kind().name()),
        plan.role() == null ? null : ElementRole.valueOf(plan.role().name()),
        plan.name(),
        place.dn(),
        place.parentId(),
        place.siteId(),
        place.elementId(),
        dev.faultline.inventory.adapter.in.web.generated.Lifecycle.fromValue(
            plan.lifecycle().word()),
        plan.vendor(),
        plan.model(),
        plan.serial(),
        plan.management() == null
            ? null
            : new Management(plan.management().address(), plan.management().port()),
        plan.planned(),
        resource.observed(),
        resource.observedAt(),
        resource.version(),
        resource.createdAt(),
        resource.updatedAt());
  }
}
