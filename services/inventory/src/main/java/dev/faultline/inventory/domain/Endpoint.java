package dev.faultline.inventory.domain;

import java.net.InetAddress;
import java.util.Optional;
import java.util.regex.Pattern;

public record Endpoint(String address, int port) {

  public static final int SNMP = 161;

  private static final int LAST_PORT = 65_535;
  private static final String BYTE = "(25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)";
  private static final Pattern IPV4 = Pattern.compile(BYTE + "(\\." + BYTE + "){3}");
  private static final Pattern IPV6 = Pattern.compile("[0-9a-fA-F:.]{2,45}");
  private static final Pattern ZEROS = Pattern.compile("(^|:)0(:0)+(:|$)");

  public static Endpoint of(String address, Integer port) {
    String text = address == null ? "" : address.strip();
    return new Endpoint(canonical(text).orElse(text), port == null ? SNMP : port);
  }

  private static Optional<String> canonical(String text) {
    if (IPV4.matcher(text).matches()) {
      return Optional.of(text);
    }
    if (!text.contains(":") || !IPV6.matcher(text).matches()) {
      return Optional.empty();
    }
    try {
      String whole = InetAddress.ofLiteral(text).getHostAddress();
      return Optional.of(whole.contains(":") ? ZEROS.matcher(whole).replaceFirst("::") : whole);
    } catch (IllegalArgumentException noAddress) {
      return Optional.empty();
    }
  }

  public boolean hasAddress() {
    return canonical(address).isPresent();
  }

  boolean hasPort() {
    return port >= 1 && port <= LAST_PORT;
  }
}
