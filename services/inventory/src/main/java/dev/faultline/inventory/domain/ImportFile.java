package dev.faultline.inventory.domain;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

public record ImportFile(List<ImportRow> rows) {

  public static final int MOST_ROWS = 50_000;
  public static final List<String> COLUMNS =
      List.of(
          "dn",
          "kind",
          "name",
          "role",
          "vendor",
          "model",
          "serial",
          "lifecycle",
          "parent_dn",
          "mgmt_address",
          "mgmt_port",
          "powered_by");
  public static final String NEEDS = "depends_on";

  private static final int LONGEST_CELL = 5_000;

  public static ImportFile of(byte[] content) {
    List<List<String>> records = CsvText.records(content);
    List<String> header =
        records.isEmpty() ? List.of() : records.getFirst().stream().map(String::strip).toList();
    List<String> required = header.stream().filter(name -> !name.equals(NEEDS)).toList();
    Set<String> names = new HashSet<>(header);
    if (names.size() != header.size() || !Set.copyOf(required).equals(Set.copyOf(COLUMNS))) {
      throw new UnreadableFile(
          "The first row must name these columns: "
              + String.join(",", COLUMNS)
              + ", and may name "
              + NEEDS);
    }
    List<ImportRow> rows = new ArrayList<>(records.size());
    Map<String, Integer> seen = new HashMap<>();
    for (int index = 1; index < records.size(); index++) {
      if (records.get(index).stream().anyMatch(cell -> !cell.isBlank())) {
        rows.add(row(index + 1, header, records.get(index), seen));
      }
    }
    if (rows.isEmpty()) {
      throw new UnreadableFile("The file has no row below the names of the columns.");
    }
    return new ImportFile(rows);
  }

  private static ImportRow row(
      int number, List<String> header, List<String> found, Map<String, Integer> seen) {
    Map<String, String> cells = new HashMap<>();
    int dn = header.indexOf("dn");
    RowFault fault = null;
    if (found.size() != header.size()) {
      fault = new RowFault("wrong-row", "dn", "must have " + header.size() + " cells");
    }
    for (int column = 0; column < Math.min(found.size(), header.size()); column++) {
      String cell = found.get(column).strip();
      if (cell.length() > LONGEST_CELL
          || cell.indexOf('\0') >= 0
          || column == dn && new Place(cell, null, null, null).isTooLong()) {
        fault = new RowFault("wrong-row", header.get(column), "is too long or no text");
      } else if (!cell.isEmpty() || header.get(column).equals(NEEDS)) {
        cells.put(header.get(column), cell);
      }
    }
    ImportRow row = new ImportRow(number, cells, fault);
    return fault != null ? row : new ImportRow(number, cells, twice(row, seen).orElse(null));
  }

  private static Optional<RowFault> twice(ImportRow row, Map<String, Integer> seen) {
    RowFault fault = taken(row, "dn", row.dn(), seen);
    if (fault == null) {
      fault = taken(row, "serial", row.serial(), seen);
    }
    if (fault == null) {
      fault = taken(row, "mgmt_address", row.endpoint().map(Endpoint::toString).orElse(""), seen);
    }
    return Optional.ofNullable(fault);
  }

  private static RowFault taken(
      ImportRow row, String column, String value, Map<String, Integer> seen) {
    Integer first = value.isEmpty() ? null : seen.putIfAbsent(column + " " + value, row.number());
    return first == null
        ? null
        : new RowFault("duplicate", column, "stands in row " + first + " already");
  }
}
