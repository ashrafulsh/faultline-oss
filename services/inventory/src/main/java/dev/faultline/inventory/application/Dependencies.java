package dev.faultline.inventory.application;

import dev.faultline.inventory.application.RelationStore.Seen;
import dev.faultline.inventory.application.ResourceStore.Named;
import dev.faultline.inventory.domain.Group;
import dev.faultline.inventory.domain.Need;
import dev.faultline.inventory.domain.Node;
import dev.faultline.inventory.domain.Node.Ref;
import dev.faultline.inventory.domain.Node.Type;
import dev.faultline.inventory.domain.Relation;
import dev.faultline.inventory.domain.RelationType;
import dev.faultline.inventory.domain.Resource;
import dev.faultline.inventory.domain.Service;
import dev.faultline.inventory.domain.ServiceState;
import dev.faultline.platform.Uuid7;
import dev.faultline.platform.audit.Audit;
import dev.faultline.platform.tenancy.TenantContext;
import dev.faultline.platform.web.Problems;
import dev.faultline.platform.web.Problems.FieldError;
import dev.faultline.platform.web.Versions;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Component
@Transactional
public class Dependencies {

  public record Held(List<Group> groups, int version) {}

  private record Shown(String name, int minUp, List<String> providers) {}

  private final ServiceStore services;
  private final ResourceStore resources;
  private final RelationStore relations;
  private final InventoryNews news;
  private final Audit audit;
  private final Clock clock;

  Dependencies(
      ServiceStore services,
      ResourceStore resources,
      RelationStore relations,
      InventoryNews news,
      Audit audit,
      Clock clock) {
    this.services = services;
    this.resources = resources;
    this.relations = relations;
    this.news = news;
    this.audit = audit;
    this.clock = clock;
  }

  @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
  public Held of(Ref dependent) {
    return dependent.type() == Type.SERVICE
        ? new Held(
            services.groups(dependent.id()),
            services.find(dependent.id()).orElseThrow(Services::notFound).version())
        : new Held(groupsOf(relations.needsOf(dependent.id())), resource(dependent.id()).version());
  }

  public Held set(Ref dependent, int version, List<Need> needs) {
    refuse(Need.faults(dependent, needs));
    UUID tenant = TenantContext.current().orElseThrow();
    resources.lockTree(tenant);
    Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
    return dependent.type() == Type.SERVICE
        ? ofService(tenant, dependent.id(), version, needs, now)
        : ofResource(tenant, dependent.id(), version, needs, now);
  }

  private Held ofService(UUID tenant, UUID id, int version, List<Need> needs, Instant now) {
    Service before = Services.expected(services, id, version);
    if (before.plan().state() == ServiceState.TERMINATED) {
      throw Problems.refusal(
          HttpStatus.CONFLICT, "service-terminated", "A terminated service needs nothing new.");
    }
    List<Group> standing = services.groups(id);
    List<Group> groups = groups(needs, standing, now);
    if (areSame(standing, groups)) {
      return new Held(standing, version);
    }
    refuseCycle(id, needs);
    Service after = new Service(id, before.plan(), version + 1, before.createdAt(), now);
    services.setGroups(tenant, id, groups, now);
    services.replace(after);
    services.remember(tenant, after, groups, now);
    news.service(tenant, after, groups, now);
    record(Services.OBJECT, id, standing, groups);
    return new Held(groups, after.version());
  }

  private void refuseCycle(UUID id, List<Need> needs) {
    List<UUID> needed =
        needs.stream()
            .flatMap(need -> need.providers().stream())
            .filter(provider -> provider.type() == Type.SERVICE)
            .map(Ref::id)
            .toList();
    if (!needed.isEmpty() && services.needs(needed, id)) {
      throw refusal(
          "service-cycle", "/groups", "One of these services needs this service already.");
    }
  }

  private Held ofResource(UUID tenant, UUID id, int version, List<Need> needs, Instant now) {
    Resource before = resource(id);
    if (before.version() != version) {
      throw Versions.changedMeanwhile();
    }
    if (before.isRemoved()) {
      throw Problems.refusal(
          HttpStatus.CONFLICT, "resource-removed", "A removed resource cannot be changed.");
    }
    if (!needs.isEmpty() && before.plan().kind().isPlace()) {
      throw refusal("place-needs-nothing", "/groups", "A region or site needs nothing.");
    }
    List<Seen> seen = relations.needsOf(id);
    List<Relation> relationsBefore = seen.stream().map(Seen::relation).toList();
    List<Group> standing = groupsOf(seen);
    List<Group> groups = groups(needs, standing, now);
    if (areSame(standing, groups)) {
      return new Held(standing, version);
    }
    Map<UUID, Relation> wanted =
        groups.stream()
            .flatMap(
                group ->
                    group.providers().stream().map(provider -> relation(id, group, provider, now)))
            .collect(Collectors.toMap(Relation::toId, Function.identity()));
    List<Relation> gone =
        relationsBefore.stream()
            .filter(relation -> !isKept(relation, wanted.get(relation.toId())))
            .toList();
    Map<UUID, Relation> kept =
        relationsBefore.stream()
            .filter(relation -> isKept(relation, wanted.get(relation.toId())))
            .collect(Collectors.toMap(Relation::toId, Function.identity()));
    List<Relation> made =
        wanted.values().stream().filter(one -> !kept.containsKey(one.toId())).toList();
    if (!gone.isEmpty()) {
      relations.exchange(tenant, gone, List.of(), now);
    }
    if (!made.isEmpty()) {
      relations.exchange(tenant, List.of(), made, now);
    }
    Resource after =
        new Resource(
            id,
            before.plan(),
            before.place(),
            before.observed(),
            before.observedAt(),
            version + 1,
            before.createdAt(),
            now,
            null);
    List<ResourceStore.Known> changed = resources.replace(List.of(after));
    resources.remember(List.of(id), now);
    news.network(tenant, changed, gone, made, null, now);
    record("resource", id, standing, groups);
    return new Held(groups, after.version());
  }

  private static List<Group> groupsOf(List<Seen> needs) {
    return needs.stream()
        .collect(
            Collectors.groupingBy(
                need -> need.relation().attrs(), LinkedHashMap::new, Collectors.toList()))
        .entrySet()
        .stream()
        .map(
            group ->
                new Group(
                    UUID.fromString((String) group.getKey().get("groupId")),
                    (String) group.getKey().get("group"),
                    (Integer) group.getKey().get("minUp"),
                    group.getValue().stream().map(need -> node(need.other())).toList()))
        .toList();
  }

  private static Node node(Named other) {
    return new Node(Type.RESOURCE, other.id(), other.name(), other.kind().name());
  }

  private static boolean isKept(Relation standing, @Nullable Relation wanted) {
    return wanted != null && wanted.attrs().equals(standing.attrs());
  }

  private static Relation relation(UUID from, Group group, Node provider, Instant now) {
    return new Relation(
        Uuid7.at(now),
        RelationType.DEPENDS_ON,
        from,
        provider.id(),
        Map.of("groupId", group.id().toString(), "group", group.name(), "minUp", group.minUp()),
        1);
  }

  private List<Group> groups(List<Need> needs, List<Group> standing, Instant now) {
    Set<Ref> wanted =
        needs.stream().flatMap(need -> need.providers().stream()).collect(Collectors.toSet());
    Map<Ref, Node> nodes = wanted.isEmpty() ? Map.of() : services.nodes(wanted);
    refuseUnknown(needs, nodes.keySet());
    Map<String, UUID> ids = standing.stream().collect(Collectors.toMap(Group::name, Group::id));
    return needs.stream()
        .map(
            need ->
                new Group(
                    ids.getOrDefault(need.name(), Uuid7.at(now)),
                    need.name(),
                    need.minUp(),
                    need.providers().stream().map(nodes::get).toList()))
        .toList();
  }

  private static void refuseUnknown(List<Need> needs, Collection<Ref> known) {
    Map<String, String> faults = new LinkedHashMap<>();
    for (int group = 0; group < needs.size(); group++) {
      List<Ref> providers = needs.get(group).providers();
      for (int number = 0; number < providers.size(); number++) {
        if (!known.contains(providers.get(number))) {
          faults.put(
              "groups/" + group + "/providers/" + number,
              "nothing with this id can be needed; sites and regions are only places");
        }
      }
    }
    if (!faults.isEmpty()) {
      throw refusal("unknown-provider", faults);
    }
  }

  private static boolean areSame(List<Group> standing, List<Group> wanted) {
    return contentOf(standing).equals(contentOf(wanted));
  }

  private static Map<String, Map.Entry<Integer, Set<Ref>>> contentOf(List<Group> groups) {
    return groups.stream()
        .map(Group::need)
        .collect(
            Collectors.toMap(
                Need::name, need -> Map.entry(need.minUp(), Set.copyOf(need.providers()))));
  }

  private Resource resource(UUID id) {
    Resource resource = resources.find(List.of(id)).get(id);
    if (resource == null) {
      throw Problems.refusal(
          HttpStatus.NOT_FOUND, "resource-not-found", "There is no resource with this id.");
    }
    return resource;
  }

  private void record(String object, UUID id, List<Group> before, List<Group> after) {
    audit.record(
        object + ".dependencies-set",
        object,
        id.toString(),
        Map.of("groups", shown(before)),
        Map.of("groups", shown(after)),
        null);
  }

  private static List<Shown> shown(List<Group> groups) {
    return groups.stream()
        .map(
            group ->
                new Shown(
                    group.name(),
                    group.minUp(),
                    group.providers().stream().map(Node::name).toList()))
        .toList();
  }

  static void refuse(Map<String, String> faults) {
    if (!faults.isEmpty()) {
      throw refusal("validation", faults);
    }
  }

  private static RuntimeException refusal(String code, String pointer, String detail) {
    return Problems.refusal(
        HttpStatus.UNPROCESSABLE_CONTENT, code, detail, List.of(new FieldError(pointer, detail)));
  }

  private static RuntimeException refusal(String code, Map<String, String> faults) {
    return Problems.refusal(
        HttpStatus.UNPROCESSABLE_CONTENT,
        code,
        "Some fields are not right.",
        faults.entrySet().stream()
            .map(fault -> new FieldError("/" + fault.getKey(), fault.getValue()))
            .toList());
  }
}
