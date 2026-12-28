package dev.faultline.intake.domain;

import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

public record TlsOrigin(UUID authorityId, String commonName, String zone) {

  private static final Pattern COMMON_NAME =
      Pattern.compile("[\\x21-\\x7E](?:[\\x20-\\x7E]{0,62}[\\x21-\\x7E])?");

  public TlsOrigin {
    commonName = commonName == null ? "" : commonName;
    zone = zone == null ? SyslogOrigin.USUAL_ZONE : zone;
  }

  Map<String, String> faults() {
    Map<String, String> faults = new LinkedHashMap<>();
    if (authorityId == null) {
      faults.put("tls/authorityId", "choose the authority that signed the certificate");
    }
    if (!COMMON_NAME.matcher(commonName).matches()) {
      faults.put("tls/commonName", "must have 1 to 64 signs of ASCII without a space at an end");
    }
    if (!ZoneId.getAvailableZoneIds().contains(zone)) {
      faults.put("tls/zone", SyslogOrigin.UNKNOWN_ZONE);
    }
    return faults;
  }

  @Override
  public String toString() {
    return authorityId + "/" + commonName + " " + zone;
  }
}
