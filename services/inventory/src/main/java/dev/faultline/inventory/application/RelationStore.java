package dev.faultline.inventory.application;

import dev.faultline.inventory.application.ResourceStore.Named;
import dev.faultline.inventory.domain.Relation;
import dev.faultline.inventory.domain.RelationType;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface RelationStore {

  record Seen(Relation relation, Named other) {}

  int countFrom(RelationType type, UUID from);

  boolean add(UUID tenant, Relation relation, Instant now);

  Optional<Relation> find(UUID id);

  List<Seen> of(UUID resource, Instant moment, UUID after, int most);

  List<Seen> needsOf(UUID dependent);

  void remove(UUID id, Instant now);

  void exchange(UUID tenant, List<Relation> gone, List<Relation> made, Instant now);

  List<Relation> removeFrom(UUID resource, Instant now);
}
