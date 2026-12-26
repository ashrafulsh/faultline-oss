package dev.faultline.inventory.application;

import dev.faultline.inventory.application.RelationStore.Seen;
import dev.faultline.inventory.domain.Kind;
import dev.faultline.inventory.domain.Relation;
import dev.faultline.inventory.domain.RelationType;
import dev.faultline.inventory.domain.Resource;
import dev.faultline.platform.Uuid7;
import dev.faultline.platform.audit.Audit;
import dev.faultline.platform.tenancy.TenantContext;
import dev.faultline.platform.web.Problems;
import dev.faultline.platform.web.Problems.FieldError;
import dev.faultline.platform.web.Versions;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.ErrorResponseException;

@Service
@Transactional
public class Relations {

  record Joined(RelationType type, String from, String to) {}

  private static final String OBJECT = "relation";
  private static final Instant FOREVER = Instant.parse("9999-01-01T00:00:00Z");

  private final RelationStore store;
  private final ResourceStore resources;
  private final InventoryNews news;
  private final Audit audit;
  private final Clock clock;

  Relations(
      RelationStore store, ResourceStore resources, InventoryNews news, Audit audit, Clock clock) {
    this.store = store;
    this.resources = resources;
    this.news = news;
    this.audit = audit;
    this.clock = clock;
  }

  @Transactional(readOnly = true)
  public List<Seen> of(UUID resource, @Nullable Instant moment, UUID after, int most) {
    if (resources.find(List.of(resource)).isEmpty()) {
      throw Problems.refusal(
          HttpStatus.NOT_FOUND, "resource-not-found", "There is no resource with this id.");
    }
    return store.of(resource, moment == null ? FOREVER : moment, after, most);
  }

  public Relation create(RelationType type, UUID fromId, UUID toId) {
    if (fromId.equals(toId)) {
      throw refusal("invalid-relation", "/toId", "A resource cannot be joined to itself.");
    }
    refuseNeeds(type);
    UUID tenant = TenantContext.current().orElseThrow();
    resources.lockTree(tenant);
    Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
    Map<UUID, Resource> ends = resources.find(List.of(fromId, toId));
    Resource first = end(ends.get(fromId), "/fromId");
    Resource second = end(ends.get(toId), "/toId");
    boolean isTurned = type == RelationType.CONNECTS && goesTheOtherWay(first, second);
    Resource from = isTurned ? second : first;
    Resource to = isTurned ? first : second;
    Kind fromKind = from.plan().kind();
    if (!type.joins(fromKind, to.plan().kind())) {
      throw refusal(
          "invalid-relation",
          "/type",
          type + " cannot join " + first.plan().kind() + " and " + second.plan().kind() + ".");
    }
    if (type.mostFrom(fromKind) <= store.countFrom(type, from.id())) {
      throw refusal(
          "too-many-relations",
          "/type",
          from.plan().name() + " has " + type.mostFrom(fromKind) + " of these already.");
    }
    Relation relation = new Relation(Uuid7.at(now), type, from.id(), to.id(), Map.of(), 1);
    if (!store.add(tenant, relation, now)) {
      throw Problems.refusal(
          HttpStatus.CONFLICT, "relation-exists", "These two are joined in this way already.");
    }
    news.relations(tenant, List.of(relation), false, now);
    audit.record(
        "relation.created",
        OBJECT,
        relation.id().toString(),
        null,
        new Joined(type, from.place().dn(), to.place().dn()),
        null);
    return relation;
  }

  private static void refuseNeeds(RelationType type) {
    if (type == RelationType.DEPENDS_ON) {
      throw refusal("use-dependencies", "/type", "Set the dependencies of the resource instead.");
    }
  }

  public void remove(UUID id, int version) {
    UUID tenant = TenantContext.current().orElseThrow();
    resources.lockTree(tenant);
    Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
    Relation relation =
        store
            .find(id)
            .orElseThrow(
                () ->
                    Problems.refusal(
                        HttpStatus.NOT_FOUND,
                        "relation-not-found",
                        "There is no relation with this id."));
    if (relation.version() != version) {
      throw Versions.changedMeanwhile();
    }
    refuseNeeds(relation.type());
    Map<UUID, Resource> ends = resources.find(List.of(relation.fromId(), relation.toId()));
    store.remove(id, now);
    news.relations(tenant, List.of(relation), true, now);
    audit.record(
        "relation.removed",
        OBJECT,
        id.toString(),
        new Joined(
            relation.type(),
            ends.get(relation.fromId()).place().dn(),
            ends.get(relation.toId()).place().dn()),
        null,
        null);
  }

  private static boolean goesTheOtherWay(Resource first, Resource second) {
    return first.plan().kind() == second.plan().kind()
        ? first.id().compareTo(second.id()) > 0
        : second.plan().kind() == Kind.FIBRE;
  }

  private static Resource end(@Nullable Resource resource, String pointer) {
    if (resource == null || resource.isRemoved()) {
      throw refusal("unknown-resource", pointer, "There is no resource with this id.");
    }
    return resource;
  }

  private static ErrorResponseException refusal(String code, String pointer, String detail) {
    return Problems.refusal(
        HttpStatus.UNPROCESSABLE_CONTENT, code, detail, List.of(new FieldError(pointer, detail)));
  }
}
