package dev.faultline.platform.vault;

import java.util.List;
import java.util.regex.Pattern;

public record VaultColumns(List<Column> columns) {

  public record Column(String table, String name) {

    private static final Pattern NAME = Pattern.compile("[a-z][a-z0-9_]{0,62}");

    public Column {
      if (!NAME.matcher(table).matches() || !NAME.matcher(name).matches()) {
        throw new IllegalArgumentException(table + "." + name + " is no name of a column");
      }
    }
  }

  public VaultColumns {
    columns = List.copyOf(columns);
  }
}
