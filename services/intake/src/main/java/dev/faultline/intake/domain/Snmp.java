package dev.faultline.intake.domain;

import static java.nio.charset.StandardCharsets.UTF_8;

import java.util.List;

public record Snmp(String trapOid, List<Varbind> varbinds) {

  public static final int MOST_VARBINDS = 64;
  public static final int MOST_BYTES = 32 * 1024;

  private static final int AROUND_ONE = 40;
  private static final int LONGEST_ESCAPE = 6;
  private static final char FIRST_PRINTABLE = ' ';

  public record Cut(Snmp snmp, boolean truncated) {}

  public Snmp {
    varbinds = List.copyOf(varbinds);
  }

  public static Cut cut(String trapOid, List<Varbind> all) {
    int kept = 0;
    int bytes = trapOid.length();
    while (kept < Math.min(all.size(), MOST_VARBINDS)) {
      bytes += size(all.get(kept));
      if (bytes > MOST_BYTES) {
        break;
      }
      kept++;
    }
    return new Cut(new Snmp(trapOid, all.subList(0, kept)), kept < all.size());
  }

  private static int size(Varbind varbind) {
    long escaped =
        varbind.value().chars().filter(c -> c == '"' || c == '\\' || c < FIRST_PRINTABLE).count();
    return AROUND_ONE
        + varbind.oid().length()
        + varbind.type().length()
        + varbind.value().getBytes(UTF_8).length
        + (int) escaped * (LONGEST_ESCAPE - 1);
  }
}
