package dev.faultline.inventory.application;

import dev.faultline.inventory.application.ResourceStore.ExternalRef;
import dev.faultline.inventory.application.ResourceStore.Known;
import dev.faultline.inventory.domain.Endpoint;
import dev.faultline.inventory.domain.Group;
import dev.faultline.inventory.domain.Kind;
import dev.faultline.inventory.domain.Node;
import dev.faultline.inventory.domain.Place;
import dev.faultline.inventory.domain.Plan;
import dev.faultline.inventory.domain.Relation;
import dev.faultline.inventory.domain.RelationType;
import dev.faultline.inventory.domain.Role;
import dev.faultline.inventory.domain.Service;
import dev.faultline.inventory.domain.ServiceKind;
import dev.faultline.inventory.domain.ServicePlan;
import dev.faultline.platform.messaging.Event;
import dev.faultline.platform.messaging.Outbox;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;

@Component
class InventoryNews {

  record ResourceChanged(
      UUID resourceId,
      UUID tenantId,
      Kind kind,
      @Nullable Role role,
      String name,
      String dn,
      @Nullable UUID parentId,
      @Nullable UUID elementId,
      @Nullable UUID siteId,
      String lifecycle,
      @Nullable String vendor,
      @Nullable String model,
      @Nullable String serial,
      @Nullable Endpoint management,
      List<ExternalRef> externalRefs,
      int version) {}

  record RelationChanged(
      UUID relationId,
      RelationType type,
      UUID fromId,
      UUID toId,
      Map<String, Object> attrs,
      int version,
      boolean deleted) {}

  record ServiceChanged(
      UUID serviceId,
      String code,
      String name,
      ServiceKind kind,
      String criticality,
      String state,
      @Nullable String customerRef,
      List<Members> groups,
      int version) {}

  record Members(UUID groupId, int minUp, List<Node.Ref> providers) {}

  record ImportJob(UUID tenantId, UUID importId) {}

  private static final String IMPORT_JOB = "rmq:inventory.import-job";
  private static final String RESOURCES = "inventory.resource-changed.v1";
  private static final String RELATIONS = "inventory.relation-changed.v1";
  private static final String SERVICES = "inventory.service-changed.v1";
  private static final String RESOURCE = "resource-changed";
  private static final Comparator<Known> OUTER_FIRST =
      Comparator.comparing(known -> known.resource().place().dn());

  private final Outbox outbox;

  InventoryNews(Outbox outbox) {
    this.outbox = outbox;
  }

  void resources(UUID tenant, List<Known> changed, Instant now) {
    outbox.add(events(tenant, changed, now).toList());
  }

  void forgotten(UUID tenant, List<UUID> resources, Instant now) {
    outbox.add(resources.stream().map(id -> event(tenant, id, null, now)).toList());
  }

  void relations(UUID tenant, List<Relation> changed, boolean deleted, Instant now) {
    outbox.add(events(tenant, changed, deleted, now).toList());
  }

  void network(
      UUID tenant,
      List<Known> changed,
      List<Relation> gone,
      List<Relation> made,
      @Nullable UUID unfinished,
      Instant now) {
    List<Event> events =
        Stream.of(
                events(tenant, changed, now),
                events(tenant, gone, true, now),
                events(tenant, made, false, now),
                Stream.ofNullable(unfinished).map(file -> goesOn(tenant, file, now)))
            .flatMap(Function.identity())
            .toList();
    if (!events.isEmpty()) {
      outbox.add(events);
    }
  }

  void service(UUID tenant, Service service, List<Group> groups, Instant now) {
    ServicePlan plan = service.plan();
    ServiceChanged state =
        new ServiceChanged(
            service.id(),
            plan.code(),
            plan.name(),
            plan.kind(),
            plan.criticality().word(),
            plan.state().word(),
            plan.customerRef(),
            groups.stream()
                .map(group -> new Members(group.id(), group.minUp(), group.need().providers()))
                .toList(),
            service.version());
    outbox.add(List.of(service(tenant, service.id(), state, now)));
  }

  void serviceGone(UUID tenant, UUID service, Instant now) {
    outbox.add(List.of(service(tenant, service, null, now)));
  }

  private static Event service(
      UUID tenant, UUID service, @Nullable ServiceChanged state, Instant now) {
    return new Event(SERVICES, tenant + ":" + service, "service-changed", 1, now, state);
  }

  void importGoesOn(UUID tenant, UUID file, Instant now) {
    outbox.add(List.of(goesOn(tenant, file, now)));
  }

  private static Event goesOn(UUID tenant, UUID file, Instant now) {
    return new Event(
        IMPORT_JOB, tenant + ":" + file, "import-batch", 1, now, new ImportJob(tenant, file));
  }

  private static Stream<Event> events(UUID tenant, List<Known> changed, Instant now) {
    return changed.stream()
        .sorted(OUTER_FIRST)
        .map(known -> event(tenant, known.resource().id(), state(tenant, known), now));
  }

  private static Stream<Event> events(
      UUID tenant, List<Relation> changed, boolean deleted, Instant now) {
    return changed.stream()
        .map(
            relation ->
                new Event(
                    RELATIONS,
                    tenant + ":" + relation.id(),
                    "relation-changed",
                    1,
                    now,
                    new RelationChanged(
                        relation.id(),
                        relation.type(),
                        relation.fromId(),
                        relation.toId(),
                        relation.attrs(),
                        deleted ? relation.version() + 1 : relation.version(),
                        deleted)));
  }

  private static Event event(
      UUID tenant, UUID resource, @Nullable ResourceChanged state, Instant now) {
    return new Event(RESOURCES, tenant + ":" + resource, RESOURCE, 1, now, state);
  }

  private static ResourceChanged state(UUID tenant, Known known) {
    Plan plan = known.resource().plan();
    Place place = known.resource().place();
    return new ResourceChanged(
        known.resource().id(),
        tenant,
        plan.kind(),
        plan.role(),
        plan.name(),
        place.dn(),
        place.parentId(),
        place.elementId(),
        place.siteId(),
        plan.lifecycle().word(),
        plan.vendor(),
        plan.model(),
        plan.serial(),
        plan.management(),
        known.externalRefs(),
        known.resource().version());
  }
}
