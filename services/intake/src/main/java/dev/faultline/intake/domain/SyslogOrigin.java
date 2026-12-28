package dev.faultline.intake.domain;

import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

public record SyslogOrigin(String host, String address, String zone) {

  static final String USUAL_ZONE = "UTC";
  static final String UNKNOWN_ZONE = "must be a time zone such as Europe/Lisbon or UTC";
  private static final Pattern HOST = Pattern.compile("[a-z0-9][a-z0-9._:-]{0,252}");

  public SyslogOrigin {
    host = host == null ? "" : host.toLowerCase(Locale.ROOT);
    address = address == null ? "" : AddressRange.canonical(address).orElse(address);
    zone = zone == null ? USUAL_ZONE : zone;
  }

  Map<String, String> faults() {
    Map<String, String> faults = new LinkedHashMap<>();
    if (!HOST.matcher(host).matches()) {
      faults.put(
          "syslog/host",
          "must have 1 to 253 letters, digits, dots, colons, - or _ and begin with a letter or digit");
    }
    if (AddressRange.canonical(address).isEmpty()) {
      faults.put("syslog/address", "must be an IPv4 or IPv6 address");
    }
    if (!ZoneId.getAvailableZoneIds().contains(zone)) {
      faults.put("syslog/zone", UNKNOWN_ZONE);
    }
    return faults;
  }

  @Override
  public String toString() {
    return host + "@" + address + " " + zone;
  }
}
