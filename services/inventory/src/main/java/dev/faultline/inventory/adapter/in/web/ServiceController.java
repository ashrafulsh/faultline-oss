package dev.faultline.inventory.adapter.in.web;

import dev.faultline.inventory.adapter.in.web.generated.Criticality;
import dev.faultline.inventory.adapter.in.web.generated.Service;
import dev.faultline.inventory.adapter.in.web.generated.ServiceKind;
import dev.faultline.inventory.adapter.in.web.generated.ServicePage;
import dev.faultline.inventory.adapter.in.web.generated.ServiceState;
import dev.faultline.inventory.adapter.in.web.generated.ServicesApi;
import dev.faultline.inventory.application.ResourceStore.Position;
import dev.faultline.inventory.application.ServiceStore.Filter;
import dev.faultline.inventory.application.Services;
import dev.faultline.inventory.domain.ServicePlan;
import dev.faultline.platform.identity.Permission;
import dev.faultline.platform.identity.RequiresPermission;
import dev.faultline.platform.web.Pages;
import dev.faultline.platform.web.Problems;
import dev.faultline.platform.web.Versions;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

@RestController
class ServiceController implements ServicesApi {

  private final Services services;

  ServiceController(Services services) {
    this.services = services;
  }

  @Override
  @RequiresPermission(Permission.SERVICE_READ)
  public ResponseEntity<ServicePage> listServices(
      @Nullable String kind,
      @Nullable String criticality,
      @Nullable String state,
      @Nullable String search,
      Integer limit,
      @Nullable String cursor) {
    if (search != null && !ServicePlan.isName(search)) {
      throw Problems.invalid("/search", "search must be the beginning of a name or code");
    }
    Filter filter =
        new Filter(
            kind == null
                ? null
                : ResourceFields.oneOf(
                    dev.faultline.inventory.domain.ServiceKind.class, "/kind", kind),
            criticality == null
                ? null
                : known(dev.faultline.inventory.domain.Criticality.of(criticality), "/criticality"),
            state == null
                ? null
                : known(dev.faultline.inventory.domain.ServiceState.of(state), "/state"),
            search == null ? "" : search);
    Pages<dev.faultline.inventory.domain.Service> page =
        Pages.of(
            services.page(
                filter,
                Pages.after(cursor, Position.START, Places::position),
                Pages.oneMoreThan(limit)),
            limit,
            last -> Pages.placeOf(last.plan().name(), last.id()));
    return ResponseEntity.ok(
        new ServicePage(
            page.items().stream().map(ServiceController::shown).toList(), page.nextCursor()));
  }

  private static <T> T known(Optional<T> value, String pointer) {
    return value.orElseThrow(
        () -> Problems.invalid(pointer, "must be one of the values in the list"));
  }

  @Override
  @RequiresPermission(Permission.INVENTORY_WRITE)
  public ResponseEntity<Service> createService(String idempotencyKey, JsonNode body) {
    return answer(HttpStatus.CREATED, services.create(new ServiceFields(body).made()));
  }

  @Override
  @RequiresPermission(Permission.SERVICE_READ)
  public ResponseEntity<Service> getService(UUID id) {
    return answer(HttpStatus.OK, services.get(id));
  }

  @Override
  @RequiresPermission(Permission.INVENTORY_WRITE)
  public ResponseEntity<Service> changeService(String ifMatch, UUID id, JsonNode body) {
    return answer(
        HttpStatus.OK,
        services.change(id, Versions.wanted(ifMatch), new ServiceFields(body)::changed));
  }

  @Override
  @RequiresPermission(Permission.INVENTORY_WRITE)
  public ResponseEntity<Void> removeService(String ifMatch, UUID id) {
    services.remove(id, Versions.wanted(ifMatch));
    return ResponseEntity.noContent().build();
  }

  private static ResponseEntity<Service> answer(
      HttpStatus status, dev.faultline.inventory.domain.Service service) {
    return ResponseEntity.status(status).eTag(Versions.tag(service.version())).body(shown(service));
  }

  private static Service shown(dev.faultline.inventory.domain.Service service) {
    ServicePlan plan = service.plan();
    return new Service(
        service.id(),
        plan.name(),
        plan.code(),
        ServiceKind.valueOf(plan.kind().name()),
        Criticality.valueOf(plan.criticality().name()),
        ServiceState.valueOf(plan.state().name()),
        plan.customerRef(),
        service.version(),
        service.createdAt(),
        service.updatedAt());
  }
}
