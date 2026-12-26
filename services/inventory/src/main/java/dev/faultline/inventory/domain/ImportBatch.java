package dev.faultline.inventory.domain;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;

public final class ImportBatch {

  public enum Outcome {
    CREATE,
    UPDATE,
    SAME,
    ERROR
  }

  public record Held(Resource resource, List<Relation> relations) {}

  public record Report(int number, Outcome outcome, RowFault fault) {}

  private static final int MOST_POWER_UNITS = 2;
  private static final int MOST_NEEDS = 100;
  private static final String GROUP = "uplink";

  private final Map<String, Held> held = new HashMap<>();
  private final Map<String, String> serials = new HashMap<>();
  private final Map<Endpoint, String> endpoints = new HashMap<>();
  private final IdMaker ids;
  private final Instant now;

  private final List<Report> reports = new ArrayList<>();
  private final List<Resource> written = new ArrayList<>();
  private final List<Relation> made = new ArrayList<>();
  private final List<Relation> gone = new ArrayList<>();

  public interface IdMaker {
    UUID next();
  }

  public ImportBatch(List<Held> standing, IdMaker ids, Instant now) {
    this.ids = ids;
    this.now = now;
    standing.forEach(this::remember);
  }

  private void remember(Held one) {
    Plan plan = one.resource().plan();
    String dn = one.resource().place().dn();
    Held before = held.put(dn, one);
    if (before != null) {
      serials.remove(before.resource().plan().serial(), dn);
      endpoints.remove(before.resource().plan().management(), dn);
    }
    if (plan.serial() != null) {
      serials.put(plan.serial(), dn);
    }
    if (plan.management() != null) {
      endpoints.put(plan.management(), dn);
    }
  }

  public void seenBefore(List<ImportRow> rows) {
    for (ImportRow row : rows) {
      Held known = held.get(row.dn());
      Resource before = known == null ? null : known.resource();
      UUID id = before == null ? ids.next() : before.id();
      Place place = before == null ? new Place(row.dn(), null, null, null) : before.place();
      remember(
          new Held(
              resource(id, row.plan(before), place, before),
              known == null ? List.of() : known.relations()));
    }
  }

  public void take(ImportRow row) {
    try {
      if (row.fault() != null) {
        reports.add(new Report(row.number(), Outcome.ERROR, row.fault()));
      } else {
        reports.add(new Report(row.number(), taken(row), null));
      }
    } catch (WrongRow wrong) {
      reports.add(new Report(row.number(), Outcome.ERROR, wrong.fault()));
    }
  }

  private Outcome taken(ImportRow row) {
    Held known = held.get(row.dn());
    Resource before = known == null ? null : known.resource();
    Plan plan = row.plan(before);
    checkPlan(plan, before);
    Resource parent = parentOf(row);
    Optional<Place.Fault> fault = Place.fault(plan, null, parent);
    if (fault.isPresent()) {
      throw new WrongRow("invalid-parent", "parent_dn", "a " + plan.kind() + " cannot stand there");
    }
    UUID id = before == null ? ids.next() : before.id();
    Place place = Place.of(id, plan, parent);
    checkPlace(row, place);
    checkOwners(row, plan);
    List<Relation> standing = known == null ? List.of() : known.relations();
    List<Relation> powered = of(standing, RelationType.POWERED_BY);
    List<Relation> needed = of(standing, RelationType.DEPENDS_ON);
    List<Relation> units = wanted(RelationType.POWERED_BY, id, powerUnits(row, plan), Map.of());
    List<Relation> needs = row.needs().map(names -> needs(row, id, names, needed)).orElse(needed);
    List<Relation> after =
        Stream.concat(exchange(powered, units).stream(), exchange(needed, needs).stream()).toList();
    if (before == null) {
      Resource made = resource(id, plan, place, null);
      written.add(made);
      remember(new Held(made, after));
      return Outcome.CREATE;
    }
    boolean isSame =
        plan.equals(before.plan()) && needed.equals(of(after, RelationType.DEPENDS_ON));
    Resource kept = isSame ? before : resource(id, plan, before.place(), before);
    if (!isSame) {
      written.add(kept);
    }
    remember(new Held(kept, after));
    return isSame && Set.copyOf(after).equals(Set.copyOf(standing)) ? Outcome.SAME : Outcome.UPDATE;
  }

  private static void checkPlan(Plan plan, Resource before) {
    plan.faults().entrySet().stream()
        .findFirst()
        .ifPresent(
            fault -> {
              throw new WrongRow("validation", columnOf(fault.getKey()), fault.getValue());
            });
    if (before == null) {
      return;
    }
    if (before.plan().role() != plan.role()) {
      throw new WrongRow("role-fixed", "role", "never changes, it is " + before.plan().role());
    }
    Lifecycle now = before.plan().lifecycle();
    if (now != plan.lifecycle() && !now.mayBecome(plan.lifecycle())) {
      throw new WrongRow(
          "lifecycle-step",
          "lifecycle",
          "cannot go from " + now.word() + " to " + plan.lifecycle().word());
    }
  }

  private static String columnOf(String field) {
    return switch (field) {
      case "management", "management/address" -> "mgmt_address";
      case "management/port" -> "mgmt_port";
      default -> field;
    };
  }

  private Resource parentOf(ImportRow row) {
    if (row.parentDn().isEmpty()) {
      return null;
    }
    Held parent = held.get(row.parentDn());
    if (parent == null) {
      throw new WrongRow(
          "unknown-parent", "parent_dn", "must stand in the inventory or in a good row above");
    }
    return parent.resource();
  }

  private static void checkPlace(ImportRow row, Place place) {
    if (!place.dn().equals(row.dn())) {
      throw new WrongRow("dn-mismatch", "dn", "must be the parent and Kind=name");
    }
    if (place.isTooLong()) {
      throw new WrongRow("name-too-long", "dn", "is too long with all parents");
    }
  }

  private void checkOwners(ImportRow row, Plan plan) {
    String owner = plan.serial() == null ? null : serials.get(plan.serial());
    if (owner != null && !owner.equals(row.dn())) {
      throw new WrongRow("serial-taken", "serial", "belongs to " + owner);
    }
    owner = plan.management() == null ? null : endpoints.get(plan.management());
    if (owner != null && !owner.equals(row.dn())) {
      throw new WrongRow("address-taken", "mgmt_address", "belongs to " + owner);
    }
  }

  private Set<UUID> powerUnits(ImportRow row, Plan plan) {
    Set<String> names = row.powerUnits();
    if (names.size() > MOST_POWER_UNITS
        || !names.isEmpty() && plan.kind() != Kind.MANAGED_ELEMENT) {
      throw new WrongRow(
          "too-many-power-units", "powered_by", "only an element has power units, two at most");
    }
    return names.stream()
        .map(
            name -> {
              Held unit = held.get(name);
              if (unit == null || unit.resource().plan().kind() != Kind.POWER_UNIT) {
                throw new WrongRow(
                    "unknown-power-unit",
                    "powered_by",
                    "names no power unit of the inventory or of a good row above");
              }
              return unit.resource().id();
            })
        .collect(Collectors.toUnmodifiableSet());
  }

  private List<Relation> needs(
      ImportRow row, UUID dependent, Set<String> names, List<Relation> standing) {
    if (!names.isEmpty() && row.plan(null).kind().isPlace()) {
      throw new WrongRow(
          "wrong-dependency", ImportFile.NEEDS, "belongs to a region or site, which needs nothing");
    }
    if (names.size() > MOST_NEEDS || names.contains(row.dn())) {
      throw new WrongRow(
          "wrong-dependency", ImportFile.NEEDS, "names itself or more than 100 others");
    }
    Set<UUID> providers = names.stream().map(this::provider).collect(Collectors.toSet());
    String group =
        standing.stream()
            .filter(one -> GROUP.equals(one.attrs().get("group")))
            .map(one -> (String) one.attrs().get("groupId"))
            .findFirst()
            .orElseGet(() -> ids.next().toString());
    Map<String, Object> attrs = Map.of("groupId", group, "group", GROUP, "minUp", 1);
    return wanted(RelationType.DEPENDS_ON, dependent, providers, attrs);
  }

  private UUID provider(String name) {
    Held provider = held.get(name);
    if (provider == null || provider.resource().plan().kind().isPlace()) {
      throw new WrongRow(
          "unknown-provider",
          ImportFile.NEEDS,
          "names a place, or nothing of the inventory or of a good row above");
    }
    return provider.resource().id();
  }

  private List<Relation> wanted(
      RelationType type, UUID from, Set<UUID> others, Map<String, Object> attrs) {
    return others.stream()
        .map(other -> new Relation(ids.next(), type, from, other, attrs, 1))
        .toList();
  }

  private static List<Relation> of(List<Relation> relations, RelationType type) {
    return relations.stream().filter(one -> one.type() == type).toList();
  }

  private List<Relation> exchange(List<Relation> standing, List<Relation> wanted) {
    List<Relation> kept =
        standing.stream().filter(one -> wanted.stream().anyMatch(isLike(one))).toList();
    List<Relation> added =
        wanted.stream().filter(one -> standing.stream().noneMatch(isLike(one))).toList();
    gone.addAll(standing.stream().filter(one -> !kept.contains(one)).toList());
    made.addAll(added);
    return Stream.concat(kept.stream(), added.stream()).toList();
  }

  private static Predicate<Relation> isLike(Relation one) {
    return other -> other.toId().equals(one.toId()) && other.attrs().equals(one.attrs());
  }

  private Resource resource(UUID id, Plan plan, Place place, Resource before) {
    return before == null
        ? new Resource(id, plan, place, null, null, 1, now, now, null)
        : new Resource(
            id,
            plan,
            place,
            before.observed(),
            before.observedAt(),
            before.version() + 1,
            before.createdAt(),
            now,
            null);
  }

  public boolean hasErrors() {
    return reports.stream().anyMatch(report -> report.outcome() == Outcome.ERROR);
  }

  public List<Report> reports() {
    return reports;
  }

  public List<Resource> written() {
    return written;
  }

  public List<Relation> made() {
    return made;
  }

  public List<Relation> gone() {
    return gone;
  }
}
