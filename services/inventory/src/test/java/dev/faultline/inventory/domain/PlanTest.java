package dev.faultline.inventory.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigInteger;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class PlanTest {

  @Test
  void completeElementHasNoFault() {
    Plan plan =
        new Plan(
            Kind.MANAGED_ELEMENT,
            Role.AGG_ROUTER,
            " NR-AGG-03 ",
            Lifecycle.INSTALLED,
            "Acme",
            " ",
            "SN-0042",
            Endpoint.of("10.211.7.10", null),
            Map.of("speedMbps", 10_000, "note", "left rack", "spare", false));

    assertThat(plan.faults()).isEmpty();
    assertThat(plan.name()).isEqualTo("NR-AGG-03");
    assertThat(plan.model()).isNull();
    assertThat(plan.management().port()).isEqualTo(161);
  }

  @Test
  void everyWrongFieldIsNamed() {
    Plan plan =
        new Plan(
            Kind.MANAGED_ELEMENT,
            null,
            "a/b",
            Lifecycle.REMOVED,
            "a\nb",
            "m".repeat(81),
            "ab",
            Endpoint.of("router.example", 161),
            Map.of("no space", 1));

    assertThat(plan.faults())
        .containsOnlyKeys(
            "role",
            "name",
            "lifecycle",
            "vendor",
            "model",
            "serial",
            "management/address",
            "planned");
    assertThat(new Plan(null, null, null, null, null, null, null, null, null).faults())
        .containsOnlyKeys("kind", "name", "lifecycle");
  }

  @Test
  void onlyAnElementHasARoleAndAManagementAddress() {
    Plan port =
        new Plan(
            Kind.PORT,
            Role.OLT,
            "1",
            Lifecycle.PLANNED,
            null,
            null,
            null,
            Endpoint.of("10.0.0.1", 161),
            Map.of());

    assertThat(port.faults()).containsOnlyKeys("role", "management");
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "a/b", "a=b", "a\tb", "a\u0000b", "a\ud800"})
  void nameThatWouldBreakTheWayIsRefused(String name) {
    assertThat(Plan.isName(name)).isFalse();
  }

  @Test
  void nameHasAtMost120Characters() {
    assertThat(Plan.isName("é".repeat(120))).isTrue();
    assertThat(Plan.isName("a".repeat(121))).isFalse();
    assertThat(Plan.isName("\uD83D\uDCE1".repeat(120))).isTrue();
  }

  @ParameterizedTest
  @ValueSource(strings = {"abc", "ab_cd", "ünde"})
  void serialHasLettersDigitsAndDashes(String serial) {
    assertThat(
            new Plan(Kind.CARD, null, "c", Lifecycle.PLANNED, null, null, serial, null, null)
                .faults())
        .containsOnlyKeys("serial");
  }

  @Test
  void plannedValuesAreFewAndSimple() {
    assertThat(faultsOf(new HashMap<>(Collections.singletonMap("a", null)))).isNotEmpty();
    assertThat(faultsOf(Map.of("a", List.of()))).isNotEmpty();
    assertThat(faultsOf(Map.of("a", 1.5))).isNotEmpty();
    assertThat(faultsOf(Map.of("a", BigInteger.TEN.pow(30)))).isNotEmpty();
    assertThat(faultsOf(Map.of("a", "b".repeat(201)))).isNotEmpty();
    assertThat(faultsOf(values(20))).isEmpty();
    assertThat(faultsOf(values(21))).isNotEmpty();
  }

  @ParameterizedTest
  @CsvSource({
    "10.211.7.10,10.211.7.10",
    "::1,::1",
    "FD00:0:0::0001,fd00::1",
    "2001:db8:0:0:1:0:0:1,2001:db8::1:0:0:1",
    "::ffff:10.0.0.1,10.0.0.1",
    "::,::"
  })
  void addressHasOneForm(String given, String kept) {
    assertThat(Endpoint.of(given, 161).address()).isEqualTo(kept);
    assertThat(Endpoint.of(kept, 161)).isEqualTo(Endpoint.of(given, 161));
    assertThat(Endpoint.of(given, 161).hasAddress()).isTrue();
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "",
        "localhost",
        "10.1",
        "010.0.0.1",
        "256.0.0.1",
        "fe80::1%eth0",
        "1::2::3",
        "10.0.0.1/24"
      })
  void nameOrRangeIsNoAddress(String given) {
    assertThat(Endpoint.of(given, 161).hasAddress()).isFalse();
  }

  @Test
  void portLiesInItsRange() {
    assertThat(IntStream.of(0, 1, 65_535, 65_536).mapToObj(PlanTest::hasPort))
        .containsExactly(false, true, true, false);
  }

  @Test
  void f05_lifecycleGoesStepByStep() {
    Map<Lifecycle, List<Lifecycle>> steps =
        Arrays.stream(Lifecycle.values())
            .collect(
                Collectors.toMap(
                    from -> from,
                    from -> Arrays.stream(Lifecycle.values()).filter(from::mayBecome).toList()));

    assertThat(steps)
        .containsEntry(Lifecycle.PLANNED, List.of(Lifecycle.INSTALLED, Lifecycle.REMOVED))
        .containsEntry(Lifecycle.INSTALLED, List.of(Lifecycle.PENDING_REMOVAL))
        .containsEntry(Lifecycle.PENDING_REMOVAL, List.of(Lifecycle.INSTALLED, Lifecycle.REMOVED))
        .containsEntry(Lifecycle.REMOVED, List.of());
  }

  @Test
  void relationsJoinTheKindsTheyAreMadeFor() {
    assertThat(pairs(RelationType.CONNECTS)).containsExactly("PORT PORT", "FIBRE PORT");
    assertThat(pairs(RelationType.POWERED_BY)).containsExactly("MANAGED_ELEMENT POWER_UNIT");
    assertThat(pairs(RelationType.CARRIED_BY))
        .containsExactly(
            "OPTICAL_PATH FIBRE",
            "OPTICAL_PATH OPTICAL_PATH",
            "TUNNEL FIBRE",
            "TUNNEL OPTICAL_PATH");
    assertThat(pairs(RelationType.DEPENDS_ON)).hasSize(144);
    assertThat(RelationType.CONNECTS.mostFrom(Kind.FIBRE)).isEqualTo(2);
    assertThat(RelationType.CONNECTS.mostFrom(Kind.PORT)).isGreaterThan(100);
    assertThat(RelationType.POWERED_BY.mostFrom(Kind.MANAGED_ELEMENT)).isEqualTo(2);
  }

  private static List<String> pairs(RelationType type) {
    return Arrays.stream(Kind.values())
        .flatMap(
            from ->
                Arrays.stream(Kind.values())
                    .filter(to -> type.joins(from, to))
                    .map(to -> from + " " + to))
        .toList();
  }

  private static boolean hasPort(int port) {
    return Endpoint.of("10.0.0.1", port).hasPort();
  }

  private static Map<String, String> faultsOf(Map<String, Object> planned) {
    return new Plan(Kind.PORT, null, "1", Lifecycle.PLANNED, null, null, null, null, planned)
        .faults();
  }

  private static Map<String, Object> values(int count) {
    return IntStream.range(0, count)
        .boxed()
        .collect(Collectors.toMap(one -> "key" + one, one -> one));
  }
}
