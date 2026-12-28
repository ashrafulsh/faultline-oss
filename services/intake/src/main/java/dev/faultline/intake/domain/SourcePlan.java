package dev.faultline.intake.domain;

import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Stream;

public record SourcePlan(
    String name,
    SourceChannel channel,
    UUID profileId,
    UUID pollProfileId,
    UUID elementId,
    EngineId engineId,
    String v2cAddress,
    String v2cCommunity,
    SyslogOrigin syslog,
    TlsOrigin tls,
    boolean enabled,
    Integer expectedIntervalSeconds) {

  private static final Pattern NAME = Pattern.compile("[A-Za-z0-9][A-Za-z0-9_-]{0,63}");
  private static final Pattern COMMUNITY = Pattern.compile("[\\x20-\\x7E]{1,64}");
  private static final Set<SourceChannel> NOT_SNMP =
      EnumSet.of(SourceChannel.SYSLOG_UDP, SourceChannel.SYSLOG_TLS, SourceChannel.VES);
  private static final int SHORTEST_INTERVAL = 30;
  private static final int LONGEST_INTERVAL = 86_400;

  public SourcePlan {
    name = name == null ? "" : name;
    v2cAddress = v2cAddress == null ? null : AddressRange.canonical(v2cAddress).orElse(v2cAddress);
  }

  public boolean hasV2c() {
    return v2cAddress != null;
  }

  public boolean onlySwitchesOffTheLoginOf(SourcePlan standing) {
    return !enabled && standing != null && Objects.equals(profileId, standing.profileId);
  }

  public boolean onlySwitchesOffTheAddressOf(SourcePlan standing) {
    return !enabled
        && standing != null
        && v2cCommunity == null
        && Objects.equals(v2cAddress, standing.v2cAddress);
  }

  public boolean onlySwitchesOffTheHostOf(SourcePlan standing) {
    return !enabled && standing != null && Objects.equals(syslog, standing.syslog);
  }

  public boolean onlySwitchesOffTheCertificateOf(SourcePlan standing) {
    return !enabled && standing != null && Objects.equals(tls, standing.tls);
  }

  public String zone() {
    if (tls != null) {
      return tls.zone();
    }
    return syslog == null ? null : syslog.zone();
  }

  public SourcePlan withoutEngine() {
    return new SourcePlan(
        name,
        channel,
        profileId,
        pollProfileId,
        elementId,
        null,
        v2cAddress,
        v2cCommunity,
        syslog,
        tls,
        enabled,
        expectedIntervalSeconds);
  }

  @Override
  public String toString() {
    return "SourcePlan[" + name + "]";
  }

  public Map<String, String> faults(boolean keepsACommunity) {
    Map<String, String> faults = new LinkedHashMap<>();
    if (!NAME.matcher(name).matches()) {
      faults.put(
          "name", "must have 1 to 64 letters, digits, - or _ and begin with a letter or digit");
    }
    if (channel == null) {
      faults.put("channel", "must be SNMP_TRAP, SNMP_INFORM, SYSLOG_UDP, SYSLOG_TLS or VES");
    }
    if (channel != null && NOT_SNMP.contains(channel)) {
      noSnmp(faults);
    } else {
      signature(faults);
      v2c(faults, keepsACommunity);
    }
    syslog(faults);
    tls(faults);
    if (expectedIntervalSeconds != null
        && (expectedIntervalSeconds < SHORTEST_INTERVAL
            || expectedIntervalSeconds > LONGEST_INTERVAL)) {
      faults.put("expectedIntervalSeconds", "must be between 30 and 86,400");
    }
    return faults;
  }

  private void syslog(Map<String, String> faults) {
    if (syslog == null) {
      if (channel == SourceChannel.SYSLOG_UDP) {
        faults.put("syslog", "give the host name and the address of the device");
      }
    } else if (channel == SourceChannel.SYSLOG_UDP) {
      faults.putAll(syslog.faults());
    } else {
      faults.put("syslog", "belongs to a source of the channel SYSLOG_UDP");
    }
  }

  private void tls(Map<String, String> faults) {
    if (tls == null) {
      if (channel == SourceChannel.SYSLOG_TLS) {
        faults.put("tls", "give the authority and the common name of the device");
      }
    } else if (channel == SourceChannel.SYSLOG_TLS) {
      faults.putAll(tls.faults());
    } else {
      faults.put("tls", "belongs to a source of the channel SYSLOG_TLS");
    }
  }

  private void noSnmp(Map<String, String> faults) {
    Stream.of(
            Map.entry("profileId", profileId != null),
            Map.entry("engineId", engineId != null),
            Map.entry("v2cAddress", v2cAddress != null),
            Map.entry("v2cCommunity", v2cCommunity != null))
        .filter(Map.Entry::getValue)
        .forEach(field -> faults.put(field.getKey(), "belongs to SNMP; leave it empty"));
  }

  private void signature(Map<String, String> faults) {
    if (engineId != null && !engineId.isGood()) {
      faults.put("engineId", "must have 10 to 64 hex digits, not only 0 or F");
    } else if (channel == SourceChannel.SNMP_INFORM && engineId != null) {
      faults.put("engineId", "an inform is signed with our engine ID; leave it empty");
    } else if (channel == SourceChannel.SNMP_TRAP && (engineId == null) != (profileId == null)) {
      faults.put(
          engineId == null ? "engineId" : "profileId",
          "a trap of version 3 needs the engine ID and a credential profile");
    }
    if (profileId == null && !hasV2c()) {
      faults.putIfAbsent("profileId", "give a credential profile, or an address for version 2c");
    }
  }

  private void v2c(Map<String, String> faults, boolean keepsACommunity) {
    if (!hasV2c()) {
      if (v2cCommunity != null) {
        faults.put("v2cCommunity", "needs the address that uses it");
      }
      return;
    }
    if (AddressRange.canonical(v2cAddress).isEmpty()) {
      faults.put("v2cAddress", "must be an IPv4 or IPv6 address");
    }
    if (v2cCommunity == null ? !keepsACommunity : !COMMUNITY.matcher(v2cCommunity).matches()) {
      faults.put("v2cCommunity", "must have 1 to 64 letters, digits or signs of ASCII");
    }
  }
}
