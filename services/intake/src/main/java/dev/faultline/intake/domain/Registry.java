package dev.faultline.intake.domain;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

public final class Registry {

  public static final Registry EMPTY = new Registry(List.of(), Map.of(), Map.of());

  private final Map<EngineId, EngineLogin> engines;
  private final Map<String, Sender> communities;
  private final Map<UUID, List<AddressRange>> ranges;

  public Registry(
      Collection<EngineLogin> engines,
      Map<String, Sender> communities,
      Map<UUID, List<AddressRange>> ranges) {
    this.engines =
        engines.stream()
            .collect(Collectors.toUnmodifiableMap(EngineLogin::engine, Function.identity()));
    this.communities = Map.copyOf(communities);
    this.ranges = Map.copyOf(ranges);
  }

  public Collection<EngineLogin> engines() {
    return engines.values();
  }

  public Optional<EngineLogin> engine(EngineId engine) {
    return Optional.ofNullable(engines.get(engine));
  }

  public Optional<Sender> version2c(String community, String address) {
    return Optional.ofNullable(communities.get(Binding.v2c(community, address).value()))
        .filter(
            sender ->
                ranges.getOrDefault(sender.tenant(), List.of()).stream()
                    .anyMatch(range -> range.contains(address)));
  }
}
