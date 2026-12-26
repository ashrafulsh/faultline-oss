package dev.faultline.inventory.domain;

import static org.assertj.core.api.Assertions.assertThat;

import dev.faultline.inventory.domain.RegionMap.Link;
import dev.faultline.inventory.domain.RegionMap.Point;
import dev.faultline.inventory.domain.RegionMap.Spot;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class MapLayoutTest {

  @Test
  void coreStandsInTheMiddleAndNobodyOnSomebodyElse() {
    List<Spot> spots = new ArrayList<>();
    List<Link> links = new ArrayList<>();
    Spot core = add(spots, Role.CORE_ROUTER);
    for (int number = 0; number < 8; number++) {
      Spot aggregation = add(spots, Role.AGG_ROUTER);
      links.add(new Link(core.id(), aggregation.id(), 1));
      for (int radio = 0; radio < 45; radio++) {
        links.add(new Link(add(spots, Role.GNODEB).id(), aggregation.id(), 1));
      }
    }
    IntStream.range(0, 10).forEach(number -> add(spots, Role.OLT));

    List<Spot> placed = MapLayout.placed(spots, links);

    assertThat(placed).hasSameSizeAs(spots);
    assertThat(placed.getFirst().point()).isEqualTo(new Point(0, 0));
    assertThat(placed).extracting(Spot::point).doesNotContainNull().doesNotHaveDuplicates();
    assertThat(closest(placed)).isGreaterThan(20);
    assertThat(MapLayout.placed(spots, links)).isEqualTo(placed);
  }

  @Test
  void whatIsDrawnStaysAndNewOnesFindAFreePlace() {
    List<Spot> spots = new ArrayList<>();
    Spot core = add(spots, Role.CORE_ROUTER);
    Spot radio = add(spots, Role.GNODEB);
    List<Link> links = new ArrayList<>(List.of(new Link(core.id(), radio.id(), 1)));
    List<Spot> placed = new ArrayList<>(MapLayout.placed(spots, links));
    Spot second = add(placed, Role.CORE_ROUTER);
    links.add(new Link(second.id(), radio.id(), 1));

    List<Spot> after = MapLayout.placed(placed, links);

    assertThat(after.subList(0, 2)).isEqualTo(placed.subList(0, 2));
    assertThat(after).extracting(Spot::point).doesNotContainNull().doesNotHaveDuplicates();
    assertThat(MapLayout.placed(after, links)).isSameAs(after);
  }

  @Test
  void ringAndIslandsAreDrawnToo() {
    List<Spot> spots = new ArrayList<>();
    List<Spot> ring = IntStream.range(0, 4).mapToObj(n -> add(spots, Role.AGG_ROUTER)).toList();
    List<Link> links = new ArrayList<>();
    IntStream.range(0, 4)
        .forEach(n -> links.add(new Link(ring.get(n).id(), ring.get((n + 1) % 4).id(), 1)));
    Spot island = add(spots, null);
    links.add(new Link(island.id(), add(spots, Role.OLT).id(), 1));

    assertThat(MapLayout.placed(spots, links))
        .extracting(Spot::point)
        .doesNotContainNull()
        .doesNotHaveDuplicates();
    assertThat(MapLayout.placed(List.of(), List.of())).isEmpty();
  }

  @Test
  void newRadioStandsBesideTheRouterThatNeverMoved() {
    List<Spot> spots = new ArrayList<>();
    List<Link> links = new ArrayList<>();
    Spot core = add(spots, Role.CORE_ROUTER);
    Spot one = add(spots, Role.AGG_ROUTER);
    Spot other = add(spots, Role.AGG_ROUTER);
    links.add(new Link(core.id(), one.id(), 1));
    links.add(new Link(core.id(), other.id(), 1));
    links.add(new Link(one.id(), add(spots, Role.GNODEB).id(), 1));
    links.add(new Link(other.id(), add(spots, Role.GNODEB).id(), 1));
    List<Spot> drawn = new ArrayList<>(MapLayout.placed(spots, links));
    IntStream.range(0, 10)
        .forEach(n -> links.add(new Link(other.id(), add(drawn, Role.GNODEB).id(), 1)));
    Spot radio = add(drawn, Role.GNODEB);
    links.add(new Link(one.id(), radio.id(), 1));

    List<Spot> after = MapLayout.placed(drawn, links);

    assertThat(distance(after.getLast(), after.get(1)))
        .isLessThan(distance(after.getLast(), after.get(0)))
        .isLessThan(distance(after.getLast(), after.get(2)))
        .isLessThan(500);
    assertThat(closest(after)).isGreaterThanOrEqualTo(23);
  }

  @Test
  void manyIslandsBesideALargeTreeKeepTheirDistance() {
    List<Spot> spots = new ArrayList<>();
    List<Link> links = new ArrayList<>();
    Spot core = add(spots, Role.CORE_ROUTER);
    IntStream.range(0, 390)
        .forEach(n -> links.add(new Link(core.id(), add(spots, Role.OLT).id(), 1)));
    List<Spot> islands = IntStream.range(0, 100).mapToObj(n -> add(spots, Role.OLT)).toList();
    islands.forEach(island -> links.add(new Link(island.id(), add(spots, null).id(), 1)));

    List<Spot> placed = MapLayout.placed(spots, links);
    List<Spot> roots =
        placed.stream()
            .filter(spot -> islands.stream().anyMatch(i -> i.id() == spot.id()))
            .toList();

    assertThat(closest(roots)).isGreaterThan(60);
    assertThat(closest(placed)).isGreaterThanOrEqualTo(23);
  }

  @Test
  void routersStandAllAroundTwoCoresThatShareThem() {
    List<Spot> spots = new ArrayList<>();
    List<Link> links = new ArrayList<>();
    Spot core = add(spots, Role.CORE_ROUTER);
    Spot second = add(spots, Role.CORE_ROUTER);
    for (int number = 0; number < 8; number++) {
      Spot router = add(spots, Role.AGG_ROUTER);
      links.add(new Link(core.id(), router.id(), 1));
      links.add(new Link(second.id(), router.id(), 1));
    }
    for (Spot router : List.copyOf(spots.subList(2, 10))) {
      links.add(new Link(add(spots, Role.GNODEB).id(), router.id(), 1));
    }

    List<Spot> placed = MapLayout.placed(spots, links);

    List<Spot> routers = placed.subList(2, 10);
    assertThat(routers.stream().mapToInt(spot -> spot.point().x()).average().orElseThrow())
        .isBetween(-1.0, 1.0);
    assertThat(routers.stream().mapToInt(spot -> spot.point().y()).average().orElseThrow())
        .isBetween(-1.0, 1.0);
    assertThat(distance(placed.get(0), placed.get(1))).isEqualTo(260);
  }

  @Test
  void onlyWhatIsJoinedIsKept() {
    List<Spot> spots = new ArrayList<>();
    Spot core = add(spots, Role.CORE_ROUTER);
    Spot radio = add(spots, Role.GNODEB);
    add(spots, Role.OLT);
    List<Link> links = List.of(new Link(core.id(), radio.id(), 1));

    List<Spot> placed = MapLayout.placed(spots, links);

    assertThat(placed).extracting(Spot::point).doesNotContainNull();
    assertThat(MapLayout.toKeep(spots, placed, links))
        .extracting(Spot::id)
        .containsExactly(core.id(), radio.id());
    assertThat(MapLayout.toKeep(placed, placed, links)).isEmpty();
  }

  private static double distance(Spot one, Spot other) {
    return Math.hypot(one.point().x() - other.point().x(), one.point().y() - other.point().y());
  }

  private static double closest(List<Spot> placed) {
    double best = Double.MAX_VALUE;
    for (Spot one : placed) {
      for (Spot other : placed) {
        if (!one.id().equals(other.id())) {
          best = Math.min(best, distance(one, other));
        }
      }
    }
    return best;
  }

  private static Spot add(List<Spot> spots, Role role) {
    Spot spot = new Spot(UUID.randomUUID(), "N" + spots.size(), role, 1, null);
    spots.add(spot);
    return spot;
  }
}
