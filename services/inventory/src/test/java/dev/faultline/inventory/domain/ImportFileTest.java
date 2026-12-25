package dev.faultline.inventory.domain;

import static java.nio.charset.StandardCharsets.ISO_8859_1;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ImportFileTest {

  private static final String HEAD = String.join(",", ImportFile.COLUMNS) + "\n";
  private static final String REGION = "Region=NR,REGION,NR,,,,,,,,,\n";

  @Test
  void rowKeepsItsNumberInTheFile() {
    ImportFile file = read(HEAD + REGION + ",,,,,,,,,,,\n\nRegion=S,REGION,S,,,,,,,,,");

    assertThat(file.rows()).extracting(ImportRow::number).containsExactly(2, 5);
    assertThat(file.rows().getFirst().cells())
        .isEqualTo(Map.of("dn", "Region=NR", "kind", "REGION", "name", "NR"));
    assertThat(file.rows()).extracting(ImportRow::fault).containsOnlyNulls();
  }

  @ParameterizedTest
  @ValueSource(strings = {"\n", "\r\n", "\r"})
  void everyKindOfLineEndAndAMarkAtTheStartAreRead(String end) {
    ImportFile file = read("\uFEFF" + (HEAD + REGION).replace("\n", end));

    assertThat(file.rows()).singleElement().extracting(ImportRow::dn).isEqualTo("Region=NR");
  }

  @Test
  void columnsMayComeInAnyOrder() {
    List<String> turned = ImportFile.COLUMNS.reversed();
    ImportFile file = read(String.join(",", turned) + "\n,,,,,,,,,NR,REGION,Region=NR\n");

    assertThat(file.rows().getFirst().dn()).isEqualTo("Region=NR");
    assertThat(file.rows().getFirst().cells()).containsEntry("name", "NR");
  }

  @Test
  void quotedCellMayHoldCommasQuotesAndLines() {
    ImportFile file = read(HEAD + "a,REGION,\"N\"\"R, \n1\",,Acme,,,,,,,\n");

    assertThat(file.rows().getFirst().cells())
        .containsEntry("name", "N\"R, \n1")
        .containsEntry("vendor", "Acme");
  }

  @Test
  void rowWithTooManyCellsKeepsOnlyWhatShowsIt() {
    ImportFile file = read(HEAD + "a" + ",a".repeat(1_000_000) + "\n" + REGION);

    assertThat(CsvText.records(("a" + ",a".repeat(99)).getBytes(UTF_8)).getFirst()).hasSize(13);
    assertThat(file.rows().getFirst().fault().code()).isEqualTo("wrong-row");
    assertThat(file.rows().getLast().fault()).isNull();
  }

  @Test
  void powerUnitsAreReadOnceWithoutBlanks() {
    String units = "; P1 ;P2;" + " ".repeat(4_000) + "P1 ;";
    ImportFile file = read(HEAD + "a,MANAGED_ELEMENT,a,,,,,,,,,\"" + units + "\"\n");

    assertThat(file.rows().getFirst().powerUnits()).containsExactly("P1", "P2");
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "",
        "dn,kind\n",
        "\"dn",
        "dn;kind;name;role;vendor;model;serial;lifecycle;parent_dn;mgmt_address;mgmt_port;powered_by\n"
      })
  void fileWithoutItsColumnsIsRefused(String content) {
    assertThatThrownBy(() -> read(content)).isInstanceOf(UnreadableFile.class);
  }

  @Test
  void brokenFileIsRefusedWithTheRow() {
    assertThatThrownBy(() -> read(HEAD)).hasMessageContaining("no row");
    assertThatThrownBy(() -> read(HEAD + REGION + "\"a\"b,"))
        .hasMessageStartingWith("Row 3:")
        .hasMessageContaining("closing quote");
    assertThatThrownBy(() -> read(HEAD + REGION + "\"a,"))
        .hasMessageStartingWith("Row 3:")
        .hasMessageContaining("no closing quote");
    assertThatThrownBy(() -> ImportFile.of((HEAD + "é").getBytes(ISO_8859_1)))
        .hasMessageContaining("UTF-8");
  }

  @Test
  void fileHasAtMostFiftyThousandRows() {
    assertThat(read(HEAD + REGION.repeat(50_000)).rows()).hasSize(50_000);
    assertThatThrownBy(() -> read(HEAD + REGION.repeat(50_001))).hasMessageContaining("50000");
  }

  @Test
  void rowThatCannotBeKeptIsAFaultOfThatRowOnly() {
    ImportFile file =
        read(
            HEAD
                + "Region=A,REGION,"
                + "x".repeat(1_048_576)
                + ",,,,,,,,,\n"
                + "Region=B,REGION\n"
                + "Region="
                + "é".repeat(1_000)
                + ",REGION,B,,,,,,,,,\n"
                + "Region=C,REGION,C\0,,,,,,,,,\n"
                + REGION);

    assertThat(file.rows())
        .extracting(row -> row.fault() == null ? null : row.fault().column())
        .containsExactly("name", "dn", "dn", "name", null);
    assertThat(file.rows()).allSatisfy(row -> assertThat(row.cells()).doesNotContainKey(""));
    assertThat(file.rows().get(2).cells()).doesNotContainKey("dn");
  }

  @Test
  void nameSerialAndAddressStandOnceInAFile() {
    ImportFile file =
        read(
            HEAD
                + "a,MANAGED_ELEMENT,a,OLT,,,SER-1,,,::1,161,\n"
                + "a,MANAGED_ELEMENT,a,OLT,,,SER-2,,,,,\n"
                + "b,MANAGED_ELEMENT,b,OLT,,,SER-1,,,,,\n"
                + "c,MANAGED_ELEMENT,c,OLT,,,,,,0:0:0:0:0:0:0:1,,\n"
                + "d,MANAGED_ELEMENT,d,OLT,,,,,,::1,162,\n");

    assertThat(file.rows())
        .extracting(row -> row.fault() == null ? null : row.fault().column())
        .containsExactly(null, "dn", "serial", "mgmt_address", null);
    assertThat(file.rows().get(1).fault())
        .isEqualTo(new RowFault("duplicate", "dn", "stands in row 2 already"));
  }

  private static ImportFile read(String content) {
    return ImportFile.of(content.getBytes(UTF_8));
  }
}
