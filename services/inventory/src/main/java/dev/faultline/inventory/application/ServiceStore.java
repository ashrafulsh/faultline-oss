package dev.faultline.inventory.application;

import dev.faultline.inventory.application.ResourceStore.Position;
import dev.faultline.inventory.domain.Criticality;
import dev.faultline.inventory.domain.Group;
import dev.faultline.inventory.domain.Node;
import dev.faultline.inventory.domain.Node.Ref;
import dev.faultline.inventory.domain.Service;
import dev.faultline.inventory.domain.ServiceKind;
import dev.faultline.inventory.domain.ServiceState;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

public interface ServiceStore {

  record Filter(
      @Nullable ServiceKind kind,
      @Nullable Criticality criticality,
      @Nullable ServiceState state,
      String begins) {}

  List<Service> page(Filter filter, Position after, int most);

  Optional<Service> find(UUID id);

  void add(UUID tenant, Service service);

  void replace(Service service);

  void remember(UUID tenant, Service service, List<Group> groups, Instant now);

  void remove(UUID id, Instant now);

  List<Group> groups(UUID service);

  void setGroups(UUID tenant, UUID service, List<Group> groups, Instant now);

  Map<Ref, Node> nodes(Collection<Ref> wanted);

  boolean needs(Collection<UUID> services, UUID other);

  List<Node> usersOf(UUID service, int most);
}
