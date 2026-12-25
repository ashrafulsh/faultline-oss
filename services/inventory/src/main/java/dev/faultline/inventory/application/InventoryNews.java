package dev.faultline.inventory.application;

import dev.faultline.inventory.application.ResourceStore.ExternalRef;
import dev.faultline.inventory.application.ResourceStore.Known;
import dev.faultline.inventory.domain.Endpoint;
import dev.faultline.inventory.domain.Kind;
import dev.faultline.inventory.domain.Place;
import dev.faultline.inventory.domain.Plan;
import dev.faultline.inventory.domain.Relation;
import dev.faultline.inventory.domain.RelationType;
import dev.faultline.inventory.domain.Role;
import dev.faultline.platform.messaging.Event;
import dev.faultline.platform.messaging.Outbox;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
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

  private static final String RESOURCES = "inventory.resource-changed.v1";
  private static final String RELATIONS = "inventory.relation-changed.v1";
  private static final String RESOURCE = "resource-changed";
  private static final Comparator<Known> OUTER_FIRST =
      Comparator.comparing(known -> known.resource().place().dn());

  private final Outbox outbox;

  InventoryNews(Outbox outbox) {
    this.outbox = outbox;
  }

  void resources(UUID tenant, List<Known> changed, Instant now) {
    outbox.add(
        changed.stream()
            .sorted(OUTER_FIRST)
            .map(known -> event(tenant, known.resource().id(), state(tenant, known), now))
            .toList());
  }

  void forgotten(UUID tenant, List<UUID> resources, Instant now) {
    outbox.add(resources.stream().map(id -> event(tenant, id, null, now)).toList());
  }

  void relations(UUID tenant, List<Relation> changed, boolean deleted, Instant now) {
    outbox.add(
        changed.stream()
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
                            deleted)))
            .toList());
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
