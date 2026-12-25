package dev.faultline.inventory.domain;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

public final class ImportBatch {

  public enum Outcome {
    CREATE,
    UPDATE,
    SAME,
    ERROR
  }

  public record Held(Resource resource, List<Relation> poweredBy) {}

  public record Report(int number, Outcome outcome, RowFault fault) {}

  private static final int MOST_POWER_UNITS = 2;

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
              known == null ? List.of() : known.poweredBy()));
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
    Set<UUID> units = powerUnits(row, plan);
    if (before == null) {
      Resource made = resource(id, plan, place, null);
      written.add(made);
      remember(new Held(made, exchange(id, List.of(), units)));
      return Outcome.CREATE;
    }
    List<Relation> powered = exchange(id, known.poweredBy(), units);
    boolean isSame = plan.equals(before.plan());
    Resource after = isSame ? before : resource(id, plan, before.place(), before);
    if (!isSame) {
      written.add(after);
    }
    remember(new Held(after, powered));
    return isSame && powered.equals(known.poweredBy()) ? Outcome.SAME : Outcome.UPDATE;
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

  private List<Relation> exchange(UUID element, List<Relation> before, Set<UUID> units) {
    List<Relation> after =
        new ArrayList<>(before.stream().filter(one -> units.contains(one.toId())).toList());
    gone.addAll(before.stream().filter(one -> !units.contains(one.toId())).toList());
    Set<UUID> present = after.stream().map(Relation::toId).collect(Collectors.toSet());
    for (UUID unit : units) {
      if (!present.contains(unit)) {
        Relation relation =
            new Relation(ids.next(), RelationType.POWERED_BY, element, unit, Map.of(), 1);
        made.add(relation);
        after.add(relation);
      }
    }
    return after;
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
