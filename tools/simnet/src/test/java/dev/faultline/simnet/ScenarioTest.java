package dev.faultline.simnet;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.faultline.simnet.Element.Neighbour;
import dev.faultline.simnet.Plan.Event;
import dev.faultline.simnet.Scenario.Truth;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

class ScenarioTest {

  private static final Path FOLDER = Path.of("scenarios");

  @TempDir private static Path files;

  private static NetworkModel veldmark;
  private static NetworkModel network;

  @BeforeAll
  static void read() throws Exception {
    Networks.made(files, Networks.SEED);
    veldmark = NetworkModel.read(files, "veldmark");
    network = NetworkModel.join(List.of(veldmark, NetworkModel.read(files, "ostrel")));
  }

  static List<String> names() throws IOException {
    try (Stream<Path> found = Files.list(FOLDER)) {
      return found
          .map(file -> file.getFileName().toString().replace(".yaml", ""))
          .filter(name -> !name.equals("drift"))
          .sorted()
          .toList();
    }
  }

  @Test
  void everyStoryOfThePlanHasItsFile() throws IOException {
    assertThat(names())
        .containsExactlyInAnyOrder(
            "fibre-cut-nr12",
            "power-site",
            "core-reload",
            "card-fail",
            "two-faults",
            "flapping-port",
            "clear-first",
            "dup-and-late",
            "silent-element",
            "storm-60k",
            "upgrade-goes-wrong",
            "pm-normal",
            "pm-late",
            "pm-gap",
            "pm-corrected",
            "pm-suspect",
            "counter-wrap",
            "congestion",
            "quiet-day");
  }

  @ParameterizedTest
  @MethodSource("names")
  void everyStoryRunsDryAndTheSameEachTime(String name) throws IOException {
    Plan plan = plan(name);

    assertThat(plan.events()).isNotEmpty().isEqualTo(plan(name).events());
    assertThat(Scenario.read(FOLDER.resolve(name + ".yaml")).story()).isNotBlank();
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "fibre-cut-nr12",
        "power-site",
        "core-reload",
        "card-fail",
        "two-faults",
        "upgrade-goes-wrong"
      })
  void everyMemberOfATruthRaisesAnAlarmAndNoOutsiderIsAMember(String name) throws IOException {
    List<Truth> truths = Scenario.read(FOLDER.resolve(name + ".yaml")).truth();
    List<String> raised =
        plan(name).events().stream()
            .filter(event -> event.kind() != Kind.CLEAR && event.kind() != Kind.LINK_UP)
            .map(Event::resource)
            .toList();

    assertThat(truths)
        .isNotEmpty()
        .allSatisfy(
            truth -> {
              assertThat(raised).containsAll(truth.members());
              assertThat(Collections.disjoint(truth.members(), truth.notMembers())).isTrue();
            });
  }

  @Test
  void fibreCutRaisesNineAlarmsAndClearsNine() throws IOException {
    Plan plan = plan("fibre-cut-nr12");

    assertThat(plan.count(Kind.RAISE)).isEqualTo(9);
    assertThat(plan.count(Kind.CLEAR)).isEqualTo(9);
    assertThat(plan.events().stream().map(event -> event.at().toSeconds()))
        .startsWith(0L, 1L, 12L, 30L)
        .element(8)
        .isEqualTo(40L);
  }

  @Test
  void powerAlarmComesAfterItsNineVictims() throws IOException {
    List<Event> raised =
        plan("power-site").events().stream().filter(event -> event.kind() == Kind.RAISE).toList();

    assertThat(raised).hasSize(10);
    assertThat(raised.get(8).at()).isLessThan(Duration.ofSeconds(16));
    assertThat(raised.getLast().at()).isEqualTo(Duration.ofSeconds(20));
    assertThat(raised.getLast().resource()).isEqualTo("EH-S020-PSU-1");
  }

  @Test
  void failedCardIsFollowedByEightLossesOfSignal() throws IOException {
    Map<String, Long> codes =
        plan("card-fail").events().stream()
            .filter(event -> event.kind() == Kind.RAISE)
            .collect(Collectors.groupingBy(Event::code, Collectors.counting()));

    assertThat(codes).isEqualTo(Map.of("lineCardProblem", 1L, "lossOfSignal", 8L));
  }

  @Test
  void reloadOfTheCoreTakesAllItsPorts() throws IOException {
    Plan plan = plan("core-reload");

    assertThat(plan.count(Kind.COLD_START)).isEqualTo(1);
    assertThat(
            plan.events().stream()
                .filter(event -> event.kind() == Kind.LINK_DOWN)
                .map(Event::port)
                .distinct())
        .hasSize(24);
    assertThat(plan.count(Kind.LINK_UP)).isEqualTo(24);
  }

  @Test
  void stormSendsFiftyThousandInTenSecondsAndTenThousandAfterThem() throws IOException {
    Plan plan = plan("storm-60k");
    long first =
        plan.events().stream().filter(event -> event.at().compareTo(seconds(10)) < 0).count();

    assertThat(plan.count(Kind.RAISE)).isEqualTo(60_000);
    assertThat(first).isEqualTo(50_000);
    assertThat(plan.events().getLast().at()).isBetween(seconds(119), seconds(120));
  }

  @Test
  void portFlapsTwelveTimesInSixMinutes() throws IOException {
    Plan plan = plan("flapping-port");

    assertThat(plan.count(Kind.LINK_DOWN)).isEqualTo(12);
    assertThat(plan.count(Kind.LINK_UP)).isEqualTo(12);
    assertThat(plan.events().getLast().at()).isLessThan(Duration.ofMinutes(6));
  }

  @Test
  void clearArrivesFourSecondsBeforeItsRaise() throws IOException {
    List<Event> events = plan("clear-first").events();

    assertThat(events.getFirst().kind()).isEqualTo(Kind.LINK_DOWN);
    assertThat(events.getFirst().sentAt()).isEqualTo(events.getLast().sentAt().plusSeconds(4));
  }

  @Test
  void someMessagesComeTwiceAndSomeLate() throws IOException {
    List<Event> down =
        plan("dup-and-late").events().stream()
            .filter(event -> event.kind() == Kind.LINK_DOWN)
            .toList();
    List<Duration> delays =
        down.stream()
            .filter(event -> !event.sentAt().equals(event.at()))
            .map(event -> event.sentAt().minus(event.at()))
            .toList();

    assertThat(down).hasSize(40);
    assertThat(down.stream().filter(event -> event.copies() == 2)).hasSizeBetween(3, 14);
    assertThat(delays)
        .hasSizeBetween(1, 9)
        .allSatisfy(delay -> assertThat(delay).isBetween(seconds(1), seconds(90)));
  }

  @Test
  void quietDayBringsOneEventASecondAndEndsSixInTen() throws IOException {
    Plan plan = plan("quiet-day");
    Map<Integer, List<Event>> pairs =
        plan.events().stream().collect(Collectors.groupingBy(Event::instance));

    assertThat(plan.count(Kind.RAISE)).isEqualTo(54_000);
    assertThat(plan.events().size() / 86_400.0).isBetween(0.98, 1.02);
    assertThat(plan.count(Kind.CLEAR) / (double) plan.count(Kind.RAISE)).isBetween(0.59, 0.61);
    assertThat(pairs.values().stream().filter(pair -> pair.size() == 2))
        .allSatisfy(
            pair ->
                assertThat(pair.getLast().at().minus(pair.getFirst().at()))
                    .isBetween(Duration.ZERO, Duration.ofMinutes(15)));
  }

  @Test
  void stepThatNamesWhatDoesNotExistIsRefused() {
    assertThatThrownBy(() -> byHand("{at: 0s, element: NR-ACC-999, emit: coldStart}"))
        .hasMessageContaining("the network has no NR-ACC-999");
    assertThatThrownBy(() -> byHand("{at: 0s, element: 'XX-*', emit: coldStart}"))
        .hasMessageContaining("names no element");
    assertThatThrownBy(() -> byHand("{at: 0s, element: NR-ACC-010, emit: explode}"))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(
            () -> byHand("{at: 0s, element: NR-ACC-010, emit: coldStart, clearAfter: 5s}"))
        .hasMessageContaining("has no end");
    assertThatThrownBy(() -> byHand("{at: 0s, element: NR-ACC-010, emit: mute, tet: a}"))
        .hasMessageContaining("tet");
  }

  @Test
  void lossTakesItsShare() {
    Plan plan =
        byHand(
            "{at: 0s, element: NR-ACC-010, emit: coldStart, loss: 30,"
                + " repeat: {times: 1000, over: 10s}}");

    assertThat(plan.count(Kind.COLD_START)).isBetween(650L, 750L);
  }

  @ParameterizedTest
  @ValueSource(strings = {"192.0.2.10", "10.211.8.1", "10.0.0.1", "0.0.0.0", "::1"})
  void f07T05_targetOutsideTheNetworksOfTheDevicesIsRefused(String target) {
    assertThatThrownBy(() -> Targets.of(target, 1162, 5514, "https://127.0.0.1/"))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("never sends to");
    assertThatThrownBy(() -> Targets.of("127.0.0.1", 1162, 5514, "https://192.0.2.10/"))
        .hasMessageContaining("never sends to 192.0.2.10");
  }

  @ParameterizedTest
  @ValueSource(strings = {"10.211.7.20", "10.211.7.148", "127.0.0.1"})
  void targetAmongTheDevicesIsAccepted(String target) {
    assertThat(Targets.of(target, 1162, 5514, "https://{host}:21102/v7").ves().getHost())
        .isEqualTo(target);
  }

  @Test
  void driftIsTwelveDifferences() throws IOException {
    Drift drift = Drift.read(FOLDER.resolve("drift.yaml"));
    Map<String, Element> planned = byName(veldmark.agents());
    Map<String, Element> real = byName(drift.of(veldmark.agents()));

    assertThat(planned.keySet().stream().filter(name -> !real.containsKey(name)))
        .containsExactlyInAnyOrder("NR-ACC-030", "EH-ACC-010", "SM-ACC-010");
    assertThat(real.values().stream().filter(one -> !planned.containsKey(one.name())))
        .extracting(Element::agentPort)
        .containsExactlyInAnyOrder(10201, 10202);
    assertThat(differing(planned, real, Element::serial)).isEqualTo(1);
    assertThat(differing(planned, real, Element::model)).isEqualTo(1);
    assertThat(differing(planned, real, Element::vendor)).isEqualTo(1);
    assertThat(differing(planned, real, Element::systemName)).isEqualTo(1);
    assertThat(differing(planned, real, Element::ports)).isEqualTo(1);
    assertThat(real.get("NR-AGG-05").neighbours())
        .containsEntry(1, new Neighbour("NR-CORE-02", 10));
    assertThat(real.get("NR-CORE-02").neighbours())
        .containsEntry(10, new Neighbour("NR-AGG-05", 1));
    assertThat(real.get("NR-AGG-06").neighbours()).containsEntry(2, new Neighbour("NR-CORE-01", 9));
    assertThat(real.get("NR-CORE-01").neighbours()).containsEntry(9, new Neighbour("NR-AGG-06", 2));
    List<Element> small = NetworkModel.read(files, "ostrel").agents();
    assertThat(drift.of(small)).isEqualTo(small);
  }

  private static long differing(
      Map<String, Element> planned, Map<String, Element> real, Function<Element, Object> part) {
    return planned.entrySet().stream()
        .filter(entry -> real.containsKey(entry.getKey()))
        .filter(entry -> !part.apply(entry.getValue()).equals(part.apply(real.get(entry.getKey()))))
        .count();
  }

  private static Map<String, Element> byName(List<Element> elements) {
    return elements.stream().collect(Collectors.toMap(Element::name, element -> element));
  }

  private static Plan byHand(String step) {
    return Plan.of(Scenario.byHand(step), network, "test");
  }

  private static Plan plan(String name) throws IOException {
    return Plan.of(Scenario.read(FOLDER.resolve(name + ".yaml")), network, name);
  }

  private static Duration seconds(int seconds) {
    return Duration.ofSeconds(seconds);
  }
}
