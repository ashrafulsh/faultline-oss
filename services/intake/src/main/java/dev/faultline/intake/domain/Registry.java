package dev.faultline.intake.domain;

import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

public final class Registry {

  public static final Registry EMPTY =
      new Registry(List.of(), Map.of(), Map.of(), Map.of(), Map.of(), Anchors.NONE, Map.of());

  private final Map<EngineId, List<EngineLogin>> devices;
  private final Map<String, EngineLogin> informers;
  private final Map<String, Sender> communities;
  private final Map<String, SyslogSource> syslog;
  private final Set<String> syslogHosts;
  private final Map<String, SyslogSource> certificates;
  private final Map<String, VesLogin> ves;
  private final Anchors anchors;
  private final Map<UUID, List<AddressRange>> ranges;

  public Registry(
      Collection<EngineLogin> logins,
      Map<String, Sender> communities,
      Map<String, SyslogSource> syslog,
      Map<String, SyslogSource> certificates,
      Map<String, VesLogin> ves,
      Anchors anchors,
      Map<UUID, List<AddressRange>> ranges) {
    devices =
        logins.stream()
            .filter(login -> login.channel() == SourceChannel.SNMP_TRAP)
            .collect(Collectors.groupingBy(EngineLogin::engine));
    informers =
        logins.stream()
            .filter(login -> login.channel() == SourceChannel.SNMP_INFORM)
            .collect(
                Collectors.toUnmodifiableMap(
                    login -> login.login().userName(), Function.identity()));
    this.communities = Map.copyOf(communities);
    this.syslog = Map.copyOf(syslog);
    syslogHosts = syslog.keySet().stream().map(Registry::host).collect(Collectors.toSet());
    this.certificates = Map.copyOf(certificates);
    this.ves = Map.copyOf(ves);
    this.anchors = anchors;
    this.ranges = Map.copyOf(ranges);
  }

  public Collection<EngineLogin> devices() {
    return devices.values().stream().flatMap(List::stream).toList();
  }

  public Collection<EngineLogin> informers() {
    return informers.values();
  }

  public Optional<EngineLogin> device(EngineId engine) {
    return logins(engine).findFirst();
  }

  public Optional<EngineLogin> device(EngineId engine, String user) {
    return logins(engine)
        .filter(login -> login.login().userName().equals(user))
        .findFirst()
        .or(() -> device(engine));
  }

  private Stream<EngineLogin> logins(EngineId engine) {
    return devices.getOrDefault(engine, List.of()).stream();
  }

  public Optional<EngineLogin> informer(String user) {
    return Optional.ofNullable(informers.get(user));
  }

  public Optional<Sender> version2c(String community, String address) {
    return Optional.ofNullable(communities.get(Binding.v2c(community, address).value()))
        .filter(sender -> isIn(sender, address));
  }

  public Optional<SyslogSource> syslog(String host, String address) {
    return Optional.ofNullable(syslog.get(Binding.syslog(host, address).value()))
        .filter(source -> isIn(source.sender(), address));
  }

  public Anchors anchors() {
    return anchors;
  }

  public Optional<SyslogSource> tls(Anchors.Device device) {
    return Optional.ofNullable(
            certificates.get(
                Binding.tls(device.anchor().fingerprint(), device.commonName()).value()))
        .filter(source -> source.sender().tenant().equals(device.anchor().tenant()));
  }

  public Optional<VesLogin> ves(String user) {
    return Optional.ofNullable(ves.get(user));
  }

  public boolean isElsewhere(String host, String address) {
    return syslogHosts.contains(host.toLowerCase(Locale.ROOT))
        && !syslog.containsKey(Binding.syslog(host, address).value());
  }

  private boolean isIn(Sender sender, String address) {
    return ranges.getOrDefault(sender.tenant(), List.of()).stream()
        .anyMatch(range -> range.contains(address));
  }

  private static String host(String binding) {
    return binding.substring(0, binding.lastIndexOf('@'));
  }
}
