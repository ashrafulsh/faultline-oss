package dev.faultline.intake.domain;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

public final class Registry {

  public static final Registry EMPTY = new Registry(List.of(), Map.of(), Map.of());

  private final Map<EngineId, List<EngineLogin>> devices;
  private final Map<String, EngineLogin> informers;
  private final Map<String, Sender> communities;
  private final Map<UUID, List<AddressRange>> ranges;

  public Registry(
      Collection<EngineLogin> logins,
      Map<String, Sender> communities,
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
        .filter(
            sender ->
                ranges.getOrDefault(sender.tenant(), List.of()).stream()
                    .anyMatch(range -> range.contains(address)));
  }
}
