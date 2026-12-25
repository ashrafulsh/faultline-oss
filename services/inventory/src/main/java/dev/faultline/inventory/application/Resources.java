package dev.faultline.inventory.application;

import dev.faultline.inventory.application.ResourceStore.Filter;
import dev.faultline.inventory.application.ResourceStore.Known;
import dev.faultline.inventory.application.ResourceStore.Named;
import dev.faultline.inventory.application.ResourceStore.Past;
import dev.faultline.inventory.application.ResourceStore.Position;
import dev.faultline.inventory.domain.Endpoint;
import dev.faultline.inventory.domain.Kind;
import dev.faultline.inventory.domain.Lifecycle;
import dev.faultline.inventory.domain.Place;
import dev.faultline.inventory.domain.Plan;
import dev.faultline.inventory.domain.Relation;
import dev.faultline.inventory.domain.Resource;
import dev.faultline.inventory.domain.Role;
import dev.faultline.platform.Uuid7;
import dev.faultline.platform.audit.Audit;
import dev.faultline.platform.tenancy.TenantContext;
import dev.faultline.platform.web.Problems;
import dev.faultline.platform.web.Problems.FieldError;
import dev.faultline.platform.web.Versions;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.UnaryOperator;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.ErrorResponseException;

@Service
@Transactional
public class Resources {

  public record Wish(UnaryOperator<Plan> plan, Optional<UUID> parent) {}

  record Seen(
      Kind kind,
      @Nullable Role role,
      String dn,
      String lifecycle,
      @Nullable String vendor,
      @Nullable String model,
      @Nullable String serial,
      @Nullable Endpoint management,
      Map<String, Object> planned) {}

  private static final String OBJECT = "resource";
  private static final int USERS_NAMED = 20;

  private final ResourceStore store;
  private final RelationStore relations;
  private final InventoryNews news;
  private final Audit audit;
  private final Clock clock;

  Resources(
      ResourceStore store, RelationStore relations, InventoryNews news, Audit audit, Clock clock) {
    this.store = store;
    this.relations = relations;
    this.news = news;
    this.audit = audit;
    this.clock = clock;
  }

  @Transactional(readOnly = true)
  public Resource get(UUID id) {
    return found(id);
  }

  @Transactional(readOnly = true)
  public Resource getAt(UUID id, Instant moment) {
    return store
        .findAt(id, moment)
        .orElseThrow(
            () ->
                Problems.refusal(
                    HttpStatus.NOT_FOUND,
                    "resource-not-found",
                    "There was no resource with this id at that time."));
  }

  @Transactional(readOnly = true)
  public List<Resource> page(Filter filter, Position after, int most) {
    return store.page(filter, after, most);
  }

  @Transactional(readOnly = true)
  public List<Resource> children(UUID parent, Position after, int most) {
    found(parent);
    return store.page(new Filter(null, null, null, null, parent, ""), after, most);
  }

  @Transactional(readOnly = true)
  public List<Past> history(UUID id, int beforeVersion, int most) {
    found(id);
    return store.history(id, beforeVersion, most);
  }

  @Transactional(readOnly = true)
  public Map<Kind, Long> count() {
    return store.count();
  }

  public Resource create(Plan plan, @Nullable UUID parentId) {
    refuse(plan.faults());
    UUID tenant = lockTree();
    Instant now = now();
    Resource parent = parentId == null ? null : parent(parentId);
    refuse(Place.fault(plan, null, parent), plan, parent);
    UUID id = Uuid7.at(now);
    Place place = fitting(Place.of(id, plan, parent));
    Resource made = new Resource(id, plan, place, null, null, 1, now, now, null);
    keep(tenant, store.add(tenant, List.of(made)), now);
    audit.record("resource.created", OBJECT, id.toString(), null, seen(made), null);
    return made;
  }

  public Resource change(UUID id, int version, Wish wish) {
    UUID tenant = lockTree();
    Instant now = now();
    Resource before = expected(id, version);
    Plan plan = wish.plan().apply(before.plan());
    refuse(plan.faults());
    step(before, plan.lifecycle());
    Place place = placed(before, plan, wish.parent().orElse(before.place().parentId()));
    if (plan.equals(before.plan()) && place.equals(before.place())) {
      return before;
    }
    Resource after =
        new Resource(
            id,
            plan,
            place,
            before.observed(),
            before.observedAt(),
            version + 1,
            before.createdAt(),
            now,
            null);
    List<Known> changed = new ArrayList<>(store.replace(List.of(after)));
    if (!place.dn().equals(before.place().dn())) {
      changed.addAll(moveAllBelow(before, after, now));
    }
    keep(tenant, changed, now);
    audit.record("resource.changed", OBJECT, id.toString(), seen(before), seen(after), null);
    return after;
  }

  public void remove(UUID id, int version) {
    UUID tenant = lockTree();
    Instant now = now();
    Resource before = expected(id, version);
    List<Named> users = store.usersOf(id, before.plan().kind() == Kind.PORT, USERS_NAMED);
    if (!users.isEmpty()) {
      throw inUse(users);
    }
    step(before, Lifecycle.REMOVED);
    Resource after = removed(before, now);
    List<Relation> gone = relations.removeFrom(id, now);
    keep(tenant, store.replace(List.of(after)), now);
    if (!gone.isEmpty()) {
      news.relations(tenant, gone, true, now);
    }
    audit.record("resource.removed", OBJECT, id.toString(), seen(before), seen(after), null);
  }

  private void keep(UUID tenant, List<Known> changed, Instant now) {
    store.remember(changed.stream().map(known -> known.resource().id()).toList(), now);
    news.resources(tenant, changed, now);
  }

  private List<Known> moveAllBelow(Resource before, Resource after, Instant now) {
    Place place = after.place();
    boolean moves = !Objects.equals(before.place().parentId(), place.parentId());
    boolean isInElement =
        switch (after.plan().kind()) {
          case CARD, PORT, INTERFACE, CELL -> true;
          default -> false;
        };
    return store.moveAllBelow(
        before.place(),
        place,
        moves ? place.siteId() : null,
        moves && isInElement ? place.elementId() : null,
        now);
  }

  private Place placed(Resource before, Plan plan, @Nullable UUID parentId) {
    if (Objects.equals(parentId, before.place().parentId())) {
      return fitting(before.place().renamed(plan));
    }
    Resource parent = parentId == null ? null : parent(parentId);
    refuse(Place.fault(plan, before.place(), parent), plan, parent);
    return fitting(Place.of(before.id(), plan, parent));
  }

  private UUID lockTree() {
    UUID tenant = TenantContext.current().orElseThrow();
    store.lockTree(tenant);
    return tenant;
  }

  private Instant now() {
    return clock.instant().truncatedTo(ChronoUnit.MICROS);
  }

  private Resource found(UUID id) {
    Resource resource = store.find(List.of(id)).get(id);
    if (resource == null) {
      throw Problems.refusal(
          HttpStatus.NOT_FOUND, "resource-not-found", "There is no resource with this id.");
    }
    return resource;
  }

  private Resource expected(UUID id, int version) {
    Resource resource = found(id);
    if (resource.version() != version) {
      throw Versions.changedMeanwhile();
    }
    if (resource.isRemoved()) {
      throw Problems.refusal(
          HttpStatus.CONFLICT, "resource-removed", "A removed resource cannot be changed.");
    }
    return resource;
  }

  private Resource parent(UUID id) {
    Resource parent = store.find(List.of(id)).get(id);
    if (parent == null || parent.isRemoved()) {
      throw refusal("unknown-parent", "/parentId", "There is no parent with this id.");
    }
    return parent;
  }

  private static void refuse(Map<String, String> faults) {
    if (!faults.isEmpty()) {
      throw Problems.refusal(
          HttpStatus.UNPROCESSABLE_CONTENT,
          "validation",
          "Some fields are not right.",
          faults.entrySet().stream()
              .map(fault -> new FieldError("/" + fault.getKey(), fault.getValue()))
              .toList());
    }
  }

  private static void refuse(Optional<Place.Fault> fault, Plan plan, @Nullable Resource parent) {
    if (fault.isPresent()) {
      throw switch (fault.get()) {
        case CONTAINMENT_CYCLE ->
            refusal(
                "containment-cycle", "/parentId", "A resource cannot stand in a part of itself.");
        case INVALID_PARENT ->
            refusal(
                "invalid-parent",
                "/parentId",
                parent == null
                    ? "A resource of the kind " + plan.kind() + " needs a parent."
                    : "A resource of the kind "
                        + plan.kind()
                        + " cannot stand in one of the kind "
                        + parent.plan().kind()
                        + ".");
      };
    }
  }

  private static Place fitting(Place place) {
    if (place.isTooLong()) {
      throw refusal("name-too-long", "/name", "The whole name with all parents is too long.");
    }
    return place;
  }

  private static void step(Resource before, Lifecycle next) {
    Lifecycle now = before.plan().lifecycle();
    if (now != next && !now.mayBecome(next)) {
      throw Problems.refusal(
          HttpStatus.CONFLICT,
          "lifecycle-step",
          "The step from " + now.word() + " to " + next.word() + " is not possible.");
    }
  }

  private static ErrorResponseException refusal(String code, String pointer, String detail) {
    return Problems.refusal(
        HttpStatus.UNPROCESSABLE_CONTENT, code, detail, List.of(new FieldError(pointer, detail)));
  }

  private static ErrorResponseException inUse(List<Named> users) {
    ProblemDetail problem =
        Problems.of(
            HttpStatus.CONFLICT,
            "in-use",
            "Other resources stand in it or are joined to it. Remove or move them first.");
    problem.setProperty("users", users);
    return new ErrorResponseException(HttpStatus.CONFLICT, problem, null);
  }

  private static Resource removed(Resource before, Instant now) {
    Plan plan = before.plan();
    return new Resource(
        before.id(),
        new Plan(
            plan.kind(),
            plan.role(),
            plan.name(),
            Lifecycle.REMOVED,
            plan.vendor(),
            plan.model(),
            plan.serial(),
            plan.management(),
            plan.planned()),
        before.place(),
        before.observed(),
        before.observedAt(),
        before.version() + 1,
        before.createdAt(),
        now,
        now);
  }

  private static Seen seen(Resource resource) {
    Plan plan = resource.plan();
    return new Seen(
        plan.kind(),
        plan.role(),
        resource.place().dn(),
        plan.lifecycle().word(),
        plan.vendor(),
        plan.model(),
        plan.serial(),
        plan.management(),
        plan.planned());
  }
}
