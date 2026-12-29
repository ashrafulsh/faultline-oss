package dev.faultline.intake.domain;

import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public record UdpTable(List<Socket> sockets) {

  private static final Pattern ROW =
      Pattern.compile(
          "\\s*\\d+: [0-9A-F]+:([0-9A-F]{4}) \\S+ \\S+ [0-9A-F]+:([0-9A-F]+) .*\\s(\\d+)\\s*");
  private static final int HEX = 16;

  public record Socket(int port, long waiting, long drops) {

    private static Socket of(Matcher row) {
      return new Socket(
          Integer.parseInt(row.group(1), HEX),
          Long.parseLong(row.group(2), HEX),
          Long.parseLong(row.group(3)));
    }
  }

  public static UdpTable of(List<String> lines) {
    return new UdpTable(
        lines.stream().map(ROW::matcher).filter(Matcher::matches).map(Socket::of).toList());
  }

  public boolean isEmptyAt(Set<Integer> ports) {
    return ports.stream().allMatch(this::isEmptyAt);
  }

  private boolean isEmptyAt(int port) {
    List<Socket> own = sockets.stream().filter(one -> one.port() == port).toList();
    return !own.isEmpty() && own.stream().allMatch(one -> one.waiting() == 0);
  }
}
