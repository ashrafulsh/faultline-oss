package dev.faultline.inventory.domain;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;

import dev.faultline.inventory.domain.ImportBatch.Held;
import dev.faultline.inventory.domain.ImportBatch.Outcome;
import dev.faultline.inventory.domain.ImportBatch.Report;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class ImportBatchTest {

  private static final Instant NOW = Instant.parse("2027-01-05T10:00:00Z");
  private static final String REGION = "Region=NR,REGION,NR,,,,,installed,,,,";
  private static final String SITE = "Region=NR/Site=S1,SITE,S1,,,,,,Region=NR,,,";
  private static final String UNIT =
      "Region=NR/Site=S1/PowerUnit=P%1$s,POWER_UNIT,P%1$s,,,,,,Region=NR/Site=S1,,,";
  private static final String ROUTER =
      "Region=NR/Site=S1/ManagedElement=E1,MANAGED_ELEMENT,E1,AGG_ROUTER,Acme,X1,SER-1,installed,"
          + "Region=NR/Site=S1,10.0.0.1,161,Region=NR/Site=S1/PowerUnit=P1";

  private static final String ROUTER_DN = "Region=NR/Site=S1/ManagedElement=E1";

  @Test
  void newNetworkIsBuiltFromTheTopInOneFile() {
    ImportBatch batch = batch(List.of(), REGION, SITE, UNIT.formatted("1"), ROUTER);

    assertThat(outcomes(batch)).containsOnly(Outcome.CREATE);
    Resource router = batch.written().getLast();
    assertThat(router.place().dn()).isEqualTo("Region=NR/Site=S1/ManagedElement=E1");
    assertThat(router.place().siteId()).isEqualTo(batch.written().get(1).id());
    assertThat(router.plan().lifecycle()).isEqualTo(Lifecycle.INSTALLED);
    assertThat(router.plan().management()).isEqualTo(Endpoint.of("10.0.0.1", 161));
    assertThat(batch.written().get(1).plan().lifecycle()).isEqualTo(Lifecycle.PLANNED);
    assertThat(batch.made())
        .singleElement()
        .satisfies(
            relation -> {
              assertThat(relation.type()).isEqualTo(RelationType.POWERED_BY);
              assertThat(relation.fromId()).isEqualTo(router.id());
              assertThat(relation.toId()).isEqualTo(batch.written().get(2).id());
            });
  }

  @Test
  void sameFileAgainChangesNothing() {
    List<Held> standing = standing();

    ImportBatch again = batch(standing, REGION, SITE, UNIT.formatted("1"), ROUTER);

    assertThat(outcomes(again)).containsOnly(Outcome.SAME);
    assertThat(again.written()).isEmpty();
    assertThat(again.made()).isEmpty();
    assertThat(again.gone()).isEmpty();
  }

  @Test
  void onlyWhatIsOtherIsWritten() {
    List<Held> standing = standing();

    ImportBatch batch =
        batch(
            standing,
            SITE,
            UNIT.formatted("2"),
            ROUTER.replace("Acme", "").replace("PowerUnit=P1", "PowerUnit=P2"));

    assertThat(outcomes(batch)).containsExactly(Outcome.SAME, Outcome.CREATE, Outcome.UPDATE);
    Resource before = standing.getLast().resource();
    Resource after = batch.written().getLast();
    assertThat(after.id()).isEqualTo(before.id());
    assertThat(after.version()).isEqualTo(before.version() + 1);
    assertThat(after.plan().vendor()).isNull();
    assertThat(after.plan().model()).isEqualTo("X1");
    assertThat(after.plan().planned()).isEqualTo(before.plan().planned());
    assertThat(after.place()).isEqualTo(before.place());
    assertThat(batch.gone()).isEqualTo(standing.getLast().relations());
    assertThat(batch.made()).hasSize(1);
  }

  @Test
  void otherPowerUnitAloneIsAChangeWithoutANewVersion() {
    ImportBatch batch = batch(standing(), ROUTER.replace("Region=NR/Site=S1/PowerUnit=P1", ""));

    assertThat(outcomes(batch)).containsExactly(Outcome.UPDATE);
    assertThat(batch.written()).isEmpty();
    assertThat(batch.gone()).hasSize(1);
  }

  @Test
  void needsAreOneGroupThatKeepsItsIdAndRaisesTheVersion() {
    String second = ROUTER.replace("E1", "E2").replace("SER-1", "SER-2").replace("0.0.1", "0.0.2");
    List<Held> standing = standing();
    ImportBatch first = new ImportBatch(standing, UUID::randomUUID, NOW);
    needs(second.replace("Region=NR/Site=S1/PowerUnit=P1", ""), ROUTER_DN).forEach(first::take);
    assertThat(outcomes(first)).containsExactly(Outcome.CREATE);
    assertThat(first.made()).hasSize(1);
    Relation need = first.made().getFirst();
    assertThat(need.type()).isEqualTo(RelationType.DEPENDS_ON);
    assertThat(need.attrs()).containsEntry("group", "uplink").containsEntry("minUp", 1);

    List<Held> all = new ArrayList<>(standing);
    all.add(new Held(first.written().getFirst(), first.made()));
    ImportBatch again = new ImportBatch(all, UUID::randomUUID, NOW);
    String same = second.replace("Region=NR/Site=S1/PowerUnit=P1", "");
    needs(same, ROUTER_DN).forEach(again::take);
    rows(same).forEach(again::take);
    assertThat(outcomes(again)).containsExactly(Outcome.SAME, Outcome.SAME);
    needs(same, ROUTER_DN + "; Region=NR/Site=S1/PowerUnit=P1").forEach(again::take);
    assertThat(again.made().getFirst().attrs()).isEqualTo(need.attrs());
    assertThat(again.written().getFirst().version()).isEqualTo(2);
    needs(same, "").forEach(again::take);
    assertThat(again.gone()).hasSize(2);
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "Region=NR|unknown-provider",
        "Region=NR/Site=S1|unknown-provider",
        "Fibre=X|unknown-provider",
        "Region=NR/Site=S1/ManagedElement=E1|wrong-dependency"
      })
  void wrongNeedsAreNamed(String needs, String code) {
    ImportBatch batch = new ImportBatch(standing(), UUID::randomUUID, NOW);
    needs(ROUTER, needs).forEach(batch::take);

    assertThat(batch.reports().getFirst().fault().code()).isEqualTo(code);
    assertThat(batch.reports().getFirst().fault().column()).isEqualTo("depends_on");
  }

  @Test
  void placeNeedsNothing() {
    ImportBatch batch = new ImportBatch(standing(), UUID::randomUUID, NOW);
    needs("Region=NR/Site=S2,SITE,S2,,,,,installed,Region=NR,,,", ROUTER_DN).forEach(batch::take);
    needs("Region=NR/Site=S3,SITE,S3,,,,,installed,Region=NR,,,", "").forEach(batch::take);

    assertThat(batch.reports().getFirst().fault().code()).isEqualTo("wrong-dependency");
    assertThat(batch.reports().getLast().fault()).isNull();
  }

  private static List<ImportRow> needs(String row, String needs) {
    String head = String.join(",", ImportFile.COLUMNS) + ",depends_on\n";
    return ImportFile.of((head + row + "," + needs).getBytes(UTF_8)).rows();
  }

  @Test
  void emptyLifecycleKeepsTheOneItHas() {
    ImportBatch batch = batch(standing(), ROUTER.replace("installed", ""));

    assertThat(outcomes(batch)).containsExactly(Outcome.SAME);
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "Region=X,REGION,Y,,,,,,,,,|dn-mismatch|dn",
        "Region=X,HOUSE,X,,,,,,,,,|validation|kind",
        "Region=X,REGION,,,,,,,,,,|validation|name",
        "Region=X,REGION,X,,,,,removed,,,,|validation|lifecycle",
        "Region=X,REGION,X,,,,!,,,,,|validation|serial",
        "Region=X,REGION,X,,,,,,,10.0.0.9,,|validation|mgmt_address",
        "Region=X/Site=A,SITE,A,,,,,,Region=X,,,|unknown-parent|parent_dn",
        "Region=NR/Card=A,CARD,A,,,,,,Region=NR,,,|invalid-parent|parent_dn",
        "Region=NR/Site=B,SITE,B,,,,,,,,,|invalid-parent|parent_dn",
        "Region=NR/Site=S1/ManagedElement=E2,MANAGED_ELEMENT,E2,OLT,,,,,Region=NR/Site=S1,name,,|validation|mgmt_address",
        "Region=NR/Site=S1/ManagedElement=E2,MANAGED_ELEMENT,E2,OLT,,,,,Region=NR/Site=S1,10.0.0.9,x,|validation|mgmt_port",
        "Region=NR/Site=S1/ManagedElement=E2,MANAGED_ELEMENT,E2,OLT,,,,,Region=NR/Site=S1,10.0.0.9,70000,|validation|mgmt_port",
        "Region=NR/Site=S1/ManagedElement=E2,MANAGED_ELEMENT,E2,OLT,,,,,Region=NR/Site=S1,,161,|validation|mgmt_address",
        "Region=NR/Site=S1/ManagedElement=E2,MANAGED_ELEMENT,E2,OLT,,,SER-1,,Region=NR/Site=S1,,,|serial-taken|serial",
        "Region=NR/Site=S1/ManagedElement=E2,MANAGED_ELEMENT,E2,OLT,,,,,Region=NR/Site=S1,10.0.0.1,,|address-taken|mgmt_address",
        "Region=NR/Site=S1/ManagedElement=E2,MANAGED_ELEMENT,E2,OLT,,,,,Region=NR/Site=S1,,,Region=NR|unknown-power-unit|powered_by",
        "Region=NR/Site=S1/ManagedElement=E2,MANAGED_ELEMENT,E2,OLT,,,,,Region=NR/Site=S1,,,a;b;c|too-many-power-units|powered_by",
        "Region=NR/Site=S1,SITE,S1,,,,,,Region=NR,,,Region=NR/Site=S1/PowerUnit=P1|too-many-power-units|powered_by",
        "Region=NR/Site=S1/ManagedElement=E1,MANAGED_ELEMENT,E1,OLT,,,,,Region=NR/Site=S1,,,|role-fixed|role",
        "Region=NR,REGION,NR,,,,,planned,,,,|lifecycle-step|lifecycle"
      })
  void wrongRowIsNamedAndTheNextIsRead(String row, String code, String column) {
    ImportBatch batch = batch(standing(), row, UNIT.formatted("1"));

    assertThat(outcomes(batch)).containsExactly(Outcome.ERROR, Outcome.SAME);
    assertThat(batch.reports().getFirst().fault().code()).isEqualTo(code);
    assertThat(batch.reports().getFirst().fault().column()).isEqualTo(column);
    assertThat(batch.hasErrors()).isTrue();
    assertThat(batch.written()).isEmpty();
  }

  @Test
  void partOfARowWithAFaultHasNoParent() {
    ImportBatch batch =
        batch(
            List.of(), "Region=X,REGION,X,OLT,,,,,,,,", "Region=X/Site=A,SITE,A,,,,,,Region=X,,,");

    assertThat(batch.reports().getLast().fault().code()).isEqualTo("unknown-parent");
  }

  @Test
  void dryRunKnowsTheGoodRowsOfEarlierBatches() {
    ImportBatch batch = new ImportBatch(List.of(), UUID::randomUUID, NOW);
    batch.seenBefore(rows(REGION, SITE, UNIT.formatted("1")));

    batch.take(rows(ROUTER).getFirst());

    assertThat(outcomes(batch)).containsExactly(Outcome.CREATE);
  }

  @Test
  void whatOneRowGivesUpTheNextMayTake() {
    ImportBatch batch =
        batch(
            standing(),
            ROUTER.replace("SER-1", "SER-9").replace("10.0.0.1", "10.0.0.9"),
            ROUTER.replace("=E1", "=E2").replace(",E1,", ",E2,"));

    assertThat(outcomes(batch)).containsExactly(Outcome.UPDATE, Outcome.CREATE);
  }

  @Test
  void dryRunRemembersWhatEarlierBatchesGaveUp() {
    ImportBatch batch = new ImportBatch(standing(), UUID::randomUUID, NOW);
    batch.seenBefore(rows(ROUTER.replace("SER-1", "SER-9").replace("10.0.0.1", "10.0.0.9")));

    batch.take(rows(ROUTER.replace("=E1", "=E2").replace(",E1,", ",E2,")).getFirst());

    assertThat(outcomes(batch)).containsExactly(Outcome.CREATE);
  }

  private static List<Held> standing() {
    ImportBatch batch = batch(List.of(), REGION, SITE, UNIT.formatted("1"), ROUTER);
    return batch.written().stream()
        .map(
            one ->
                new Held(
                    withNote(one),
                    batch.made().stream()
                        .filter(relation -> relation.fromId().equals(one.id()))
                        .toList()))
        .toList();
  }

  private static Resource withNote(Resource one) {
    Plan plan = one.plan();
    return new Resource(
        one.id(),
        new Plan(
            plan.kind(),
            plan.role(),
            plan.name(),
            plan.lifecycle(),
            plan.vendor(),
            plan.model(),
            plan.serial(),
            plan.management(),
            Map.of("note", "left")),
        one.place(),
        null,
        null,
        one.version(),
        one.createdAt(),
        one.updatedAt(),
        null);
  }

  private static ImportBatch batch(List<Held> standing, String... rows) {
    ImportBatch batch = new ImportBatch(standing, UUID::randomUUID, NOW);
    rows(rows).forEach(batch::take);
    return batch;
  }

  private static List<ImportRow> rows(String... rows) {
    List<String> all = new ArrayList<>(List.of(String.join(",", ImportFile.COLUMNS)));
    all.addAll(List.of(rows));
    return ImportFile.of(String.join("\n", all).getBytes(UTF_8)).rows();
  }

  private static List<Outcome> outcomes(ImportBatch batch) {
    return batch.reports().stream().map(Report::outcome).toList();
  }
}
