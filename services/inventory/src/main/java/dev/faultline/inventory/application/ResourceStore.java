package dev.faultline.inventory.application;

import dev.faultline.inventory.domain.Endpoint;
import dev.faultline.inventory.domain.ImportBatch.Held;
import dev.faultline.inventory.domain.Kind;
import dev.faultline.inventory.domain.Lifecycle;
import dev.faultline.inventory.domain.Place;
import dev.faultline.inventory.domain.Resource;
import dev.faultline.inventory.domain.Role;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

public interface ResourceStore {

  record Filter(
      @Nullable Kind kind,
      @Nullable Role role,
      @Nullable Lifecycle lifecycle,
      @Nullable UUID site,
      @Nullable UUID parent,
      String namePrefix) {}

  record Position(String name, UUID id) {

    public static final Position START = new Position("", new UUID(0, 0));
  }

  record ExternalRef(String scheme, String value) {}

  record Known(Resource resource, List<ExternalRef> externalRefs) {}

  record Named(UUID id, Kind kind, String name, String dn) {}

  record User(UUID id, String kind, String name, String dn) {}

  record Past(
      Resource resource,
      Instant validFrom,
      @Nullable Instant validTo,
      @Nullable String actorId,
      @Nullable String actorName) {}

  void lockTree(UUID tenant);

  Map<UUID, Resource> find(Collection<UUID> ids);

  Optional<Resource> findAt(UUID id, Instant moment);

  List<Resource> page(Filter filter, Position after, int most);

  List<Past> history(UUID id, int beforeVersion, int most);

  List<User> usersOf(UUID id, boolean countsCables, int most);

  List<Known> add(UUID tenant, List<Resource> resources);

  List<Known> put(UUID tenant, List<Resource> resources);

  List<Held> standing(
      Collection<String> dns, Collection<String> serials, Collection<Endpoint> endpoints);

  List<Known> replace(List<Resource> resources);

  List<Known> moveAllBelow(
      Place before, Place after, @Nullable UUID site, @Nullable UUID element, Instant now);

  void remember(List<UUID> ids, Instant now);

  List<UUID> bury(Instant removedBefore, Instant now, int most);

  Map<Kind, Long> count();
}
