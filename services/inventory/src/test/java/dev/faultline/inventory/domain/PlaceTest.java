package dev.faultline.inventory.domain;

import static dev.faultline.inventory.domain.Kind.CARD;
import static dev.faultline.inventory.domain.Kind.CELL;
import static dev.faultline.inventory.domain.Kind.INTERFACE;
import static dev.faultline.inventory.domain.Kind.MANAGED_ELEMENT;
import static dev.faultline.inventory.domain.Kind.PORT;
import static dev.faultline.inventory.domain.Kind.RACK;
import static dev.faultline.inventory.domain.Kind.REGION;
import static dev.faultline.inventory.domain.Kind.SITE;
import static org.assertj.core.api.Assertions.assertThat;

import dev.faultline.inventory.domain.Place.Fault;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

class PlaceTest {

  private static final Map<String, List<String>> PARENTS =
      Map.ofEntries(
          Map.entry("REGION", List.of()),
          Map.entry("SITE", List.of("REGION")),
          Map.entry("RACK", List.of("SITE")),
          Map.entry("POWER_UNIT", List.of("SITE", "RACK")),
          Map.entry("MANAGED_ELEMENT", List.of("SITE", "RACK")),
          Map.entry("CARD", List.of("MANAGED_ELEMENT")),
          Map.entry("PORT", List.of("CARD", "MANAGED_ELEMENT")),
          Map.entry("INTERFACE", List.of("PORT", "MANAGED_ELEMENT")),
          Map.entry("CELL", List.of("MANAGED_ELEMENT")),
          Map.entry("FIBRE", List.of()),
          Map.entry("OPTICAL_PATH", List.of()),
          Map.entry("TUNNEL", List.of()));

  @TestFactory
  Stream<DynamicTest> f05T01_everyPairOfKindsIsAllowedOrRefused() {
    return Arrays.stream(Kind.values())
        .flatMap(
            kind ->
                Arrays.stream(Kind.values())
                    .map(
                        parent ->
                            DynamicTest.dynamicTest(
                                kind + " in " + parent,
                                () ->
                                    assertThat(
                                            Place.fault(
                                                plan(kind, "a"), null, alone(parent, Role.GNODEB)))
                                        .isEqualTo(
                                            PARENTS.get(kind.name()).contains(parent.name())
                                                ? Optional.empty()
                                                : Optional.of(Fault.INVALID_PARENT)))));
  }

  @Test
  void f05T01_onlyFourKindsStandAlone() {
    assertThat(Kind.values())
        .filteredOn(kind -> Place.fault(plan(kind, "a"), null, null).isEmpty())
        .extracting(Kind::name)
        .containsExactly("REGION", "FIBRE", "OPTICAL_PATH", "TUNNEL");
  }

  @Test
  void f05T01_cellStandsInARadioStationOnly() {
    assertThat(Role.values())
        .filteredOn(
            role -> Place.fault(plan(CELL, "a"), null, alone(MANAGED_ELEMENT, role)).isEmpty())
        .containsExactly(Role.GNODEB);
  }

  @Test
  void f05T02_nothingMovesIntoItselfOrUnderItsGrandchild() {
    Resource region = in(null, REGION, "NR");
    Resource site = in(region, SITE, "NR-S014");
    Resource element = in(site, MANAGED_ELEMENT, "NR-AGG-03");
    Resource port = in(element, PORT, "1");

    assertThat(Place.fault(site.plan(), site.place(), port)).contains(Fault.CONTAINMENT_CYCLE);
    assertThat(Place.fault(site.plan(), site.place(), element)).contains(Fault.CONTAINMENT_CYCLE);
    assertThat(Place.fault(site.plan(), site.place(), site)).contains(Fault.CONTAINMENT_CYCLE);
  }

  @Test
  void neighbourWithALongerNameIsNoGrandchild() {
    Resource region = in(null, REGION, "NR");
    Resource site = in(region, SITE, "S1");
    Resource longer = in(in(region, SITE, "S10"), RACK, "R");
    Resource element = in(site, MANAGED_ELEMENT, "E");

    assertThat(Place.fault(element.plan(), element.place(), longer)).isEmpty();
    assertThat(Place.fault(site.plan(), site.place(), longer)).contains(Fault.INVALID_PARENT);
  }

  @Test
  void nameSaysTheWayFromTheTop() {
    Resource region = in(null, REGION, "NR");
    Resource site = in(region, SITE, "NR-S014");
    Resource element = in(site, MANAGED_ELEMENT, "NR-AGG-03");
    Resource port = in(in(element, CARD, "C1"), PORT, "1");

    assertThat(in(element, PORT, "1").place().dn())
        .isEqualTo("Region=NR/Site=NR-S014/ManagedElement=NR-AGG-03/Port=1");
    assertThat(port.place().dn()).endsWith("/ManagedElement=NR-AGG-03/Card=C1/Port=1");
    assertThat(in(port, INTERFACE, "ge-0").place())
        .extracting(Place::parentId, Place::siteId, Place::elementId)
        .containsExactly(port.id(), site.id(), element.id());
    assertThat(site.place().siteId()).isEqualTo(site.id());
    assertThat(site.place().elementId()).isNull();
    assertThat(region.place().siteId()).isNull();
  }

  @Test
  void newNameKeepsTheWayToTheParent() {
    Resource site = in(in(null, REGION, "NR"), SITE, "NR-S014");

    assertThat(site.place().renamed(plan(SITE, "NR-S015")))
        .isEqualTo(new Place("Region=NR/Site=NR-S015", site.place().parentId(), site.id(), null));
  }

  @Test
  void wayThatDoesNotFitIntoAnIndexIsTooLong() {
    Resource region = in(null, REGION, "é".repeat(120));
    Resource site = in(region, SITE, "a".repeat(120));

    assertThat(new Place("a".repeat(2_000), null, null, null).isTooLong()).isFalse();
    assertThat(new Place("a".repeat(1_999) + "é", null, null, null).isTooLong()).isTrue();
    assertThat(site.place().isTooLong()).isFalse();
  }

  private static Resource alone(Kind kind, Role role) {
    return in(null, kind, "parent", role);
  }

  private static Resource in(Resource parent, Kind kind, String name) {
    return in(parent, kind, name, kind == MANAGED_ELEMENT ? Role.AGG_ROUTER : null);
  }

  private static Resource in(Resource parent, Kind kind, String name, Role role) {
    UUID id = UUID.randomUUID();
    Plan plan = new Plan(kind, role, name, Lifecycle.PLANNED, null, null, null, null, Map.of());
    return new Resource(
        id, plan, Place.of(id, plan, parent), null, null, 1, Instant.EPOCH, Instant.EPOCH, null);
  }

  private static Plan plan(Kind kind, String name) {
    return new Plan(kind, null, name, Lifecycle.PLANNED, null, null, null, null, Map.of());
  }
}
