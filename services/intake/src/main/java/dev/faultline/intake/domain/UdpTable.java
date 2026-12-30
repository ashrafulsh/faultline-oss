package dev.faultline.intake.domain;

import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public record UdpTable(List<Row> rows) {

  private static final Pattern LINE =
      Pattern.compile(
          "\\s*\\d+: [0-9A-F]+:([0-9A-F]{4}) \\S+ \\S+ [0-9A-F]+:([0-9A-F]+) .*\\s(\\d+)\\s*");
  private static final int HEX = 16;

  public record Row(int port, long waiting, long drops) {

    private static Row of(Matcher row) {
      return new Row(
          Integer.parseInt(row.group(1), HEX),
          Long.parseLong(row.group(2), HEX),
          Long.parseLong(row.group(3)));
    }
  }

  public static UdpTable of(List<String> lines) {
    return new UdpTable(
        lines.stream().map(LINE::matcher).filter(Matcher::matches).map(Row::of).toList());
  }

  public boolean isEmptyAt(Set<Integer> ports) {
    return ports.stream().allMatch(this::isEmptyAt);
  }

  public boolean has(int port) {
    return rows.stream().anyMatch(one -> one.port() == port);
  }

  public long dropsAt(int port) {
    return rows.stream().filter(one -> one.port() == port).mapToLong(Row::drops).sum();
  }

  private boolean isEmptyAt(int port) {
    List<Row> own = rows.stream().filter(one -> one.port() == port).toList();
    return !own.isEmpty() && own.stream().allMatch(one -> one.waiting() == 0);
  }
}
