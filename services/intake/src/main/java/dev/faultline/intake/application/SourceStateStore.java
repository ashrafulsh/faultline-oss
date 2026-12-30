package dev.faultline.intake.application;

import dev.faultline.intake.domain.SourceState;
import dev.faultline.intake.domain.SourceState.Word;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

public interface SourceStateStore {

  record Heard(UUID source, UUID tenant, Instant at, boolean hasHeartbeat) {}

  record Change(
      UUID source,
      UUID tenant,
      @Nullable UUID element,
      Word state,
      boolean isRemoved,
      @Nullable Instant lastSeenAt,
      @Nullable Instant lossesFrom) {}

  record LossSince(@Nullable Long count, Instant from, Instant to) {}

  void heard(Collection<Heard> sources);

  List<Change> due(Instant now, Instant listeningSince, int most);

  void store(List<Change> changes, Instant now);

  Map<UUID, LossSince> losses(List<Change> changes);

  List<SourceState.Silent> silent(int most);

  Optional<SourceState> find(UUID source);
}
