package dev.faultline.intake.application;

import dev.faultline.intake.domain.Binding;
import dev.faultline.intake.domain.Binding.Generation;
import dev.faultline.intake.domain.EngineOwner;
import dev.faultline.intake.domain.EventSource;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

public interface SourceStore {

  record Element(
      UUID id, String name, String address, Integer port, String lifecycle, int version) {}

  List<EventSource> page(Position after, int most);

  Optional<EventSource> find(UUID id);

  Optional<EventSource> lock(UUID id);

  List<EventSource> lockAllOf(UUID profile, int most);

  void bind(UUID tenant, Map<UUID, Binding> perSource, Instant now);

  void keepOnly(UUID profile, Generation kept);

  void seen(Map<UUID, Instant> perBinding);

  void add(UUID tenant, EventSource source);

  void replace(
      UUID tenant,
      EventSource before,
      EventSource after,
      Collection<Binding> gone,
      Collection<Binding> made);

  void remove(UUID id);

  List<EngineOwner> unused(Instant ownedBefore, int most);

  boolean hasElement(UUID id);

  void learn(UUID tenant, Collection<Element> elements);
}
