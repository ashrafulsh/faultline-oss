package dev.faultline.intake.domain;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;
import java.util.zip.CRC32;

public record AddressRange(String address, int bits) {

  public static final int MOST = 64;

  private static final int LEAST_BITS = 8;
  private static final int LARGEST_TAG = 1_000_000_000;
  private static final String BYTE = "(?:25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)";
  private static final Pattern IPV4 = Pattern.compile(BYTE + "(?:\\." + BYTE + "){3}");
  private static final Pattern IPV6 = Pattern.compile("[0-9a-fA-F:.]{2,45}");
  private static final Pattern ZEROS = Pattern.compile("(^|:)0(:0)+(:|$)");
  private static final Pattern BITS = Pattern.compile("\\d{1,3}");

  public static Optional<AddressRange> of(String text) {
    String[] parts = text.strip().split("/", -1);
    if (parts.length != 2 || !BITS.matcher(parts[1]).matches()) {
      return Optional.empty();
    }
    int bits = Integer.parseInt(parts[1]);
    return literal(parts[0])
        .filter(start -> bits >= LEAST_BITS && bits <= start.length * Byte.SIZE)
        .filter(start -> Arrays.equals(start, begin(start, bits)))
        .map(start -> new AddressRange(shown(start), bits));
  }

  public static Optional<String> canonical(String address) {
    return literal(address.strip()).map(AddressRange::shown);
  }

  public static String sender(InetAddress address) {
    return canonical(address.getHostAddress().replaceFirst("%.*", "")).orElseThrow();
  }

  public static int tag(List<AddressRange> ranges) {
    CRC32 sum = new CRC32();
    sum.update(
        String.join(" ", ranges.stream().map(AddressRange::toString).sorted().toList())
            .getBytes(StandardCharsets.US_ASCII));
    return (int) (sum.getValue() % LARGEST_TAG);
  }

  public boolean contains(String other) {
    byte[] start = literal(address).orElseThrow();
    return literal(other)
        .filter(bytes -> bytes.length == start.length)
        .map(bytes -> Arrays.equals(start, begin(bytes, bits)))
        .orElse(false);
  }

  public boolean overlaps(AddressRange other) {
    return bits <= other.bits ? contains(other.address) : other.contains(address);
  }

  private static byte[] begin(byte[] address, int bits) {
    byte[] start = address.clone();
    for (int at = 0; at < start.length; at++) {
      int kept = Math.clamp(bits - (long) at * Byte.SIZE, 0, Byte.SIZE);
      start[at] &= (byte) (0xFF << (Byte.SIZE - kept));
    }
    return start;
  }

  private static Optional<byte[]> literal(String text) {
    boolean isIpv6 = text.contains(":") && IPV6.matcher(text).matches();
    if (!isIpv6 && !IPV4.matcher(text).matches()) {
      return Optional.empty();
    }
    try {
      return Optional.of(InetAddress.ofLiteral(text).getAddress());
    } catch (IllegalArgumentException noAddress) {
      return Optional.empty();
    }
  }

  private static String shown(byte[] address) {
    try {
      String whole = InetAddress.getByAddress(address).getHostAddress();
      return whole.contains(":") ? ZEROS.matcher(whole).replaceFirst("::") : whole;
    } catch (UnknownHostException impossible) {
      throw new IllegalStateException(impossible);
    }
  }

  @Override
  public String toString() {
    return address + "/" + bits;
  }
}
