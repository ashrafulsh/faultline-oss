package dev.faultline.inventory.adapter.in.web;

import dev.faultline.inventory.adapter.in.web.generated.Dependencies;
import dev.faultline.inventory.adapter.in.web.generated.DependenciesApi;
import dev.faultline.inventory.adapter.in.web.generated.DependencyGroup;
import dev.faultline.inventory.adapter.in.web.generated.NetworkNode;
import dev.faultline.inventory.adapter.in.web.generated.NodeType;
import dev.faultline.inventory.adapter.in.web.generated.WantedDependencies;
import dev.faultline.inventory.adapter.in.web.generated.WantedGroup;
import dev.faultline.inventory.adapter.in.web.generated.WantedProvider;
import dev.faultline.inventory.application.Dependencies.Held;
import dev.faultline.inventory.domain.Need;
import dev.faultline.inventory.domain.Node;
import dev.faultline.inventory.domain.Node.Ref;
import dev.faultline.inventory.domain.Node.Type;
import dev.faultline.platform.identity.Permission;
import dev.faultline.platform.identity.RequiresPermission;
import dev.faultline.platform.web.Problems;
import dev.faultline.platform.web.Versions;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RestController;

@RestController
class DependencyController implements DependenciesApi {

  private final dev.faultline.inventory.application.Dependencies dependencies;

  DependencyController(dev.faultline.inventory.application.Dependencies dependencies) {
    this.dependencies = dependencies;
  }

  @Override
  @RequiresPermission(Permission.SERVICE_READ)
  public ResponseEntity<Dependencies> getServiceDependencies(UUID id) {
    return answer(dependencies.of(new Ref(Type.SERVICE, id)));
  }

  @Override
  @RequiresPermission(Permission.INVENTORY_READ)
  public ResponseEntity<Dependencies> getResourceDependencies(UUID id) {
    return answer(dependencies.of(new Ref(Type.RESOURCE, id)));
  }

  @Override
  @RequiresPermission(Permission.INVENTORY_WRITE)
  public ResponseEntity<Dependencies> setServiceDependencies(
      String ifMatch, UUID id, WantedDependencies body) {
    return set(new Ref(Type.SERVICE, id), ifMatch, body);
  }

  @Override
  @RequiresPermission(Permission.INVENTORY_WRITE)
  public ResponseEntity<Dependencies> setResourceDependencies(
      String ifMatch, UUID id, WantedDependencies body) {
    return set(new Ref(Type.RESOURCE, id), ifMatch, body);
  }

  private ResponseEntity<Dependencies> set(Ref dependent, String ifMatch, WantedDependencies body) {
    List<Need> needs =
        given(body.getGroups(), "/groups").stream().map(DependencyController::need).toList();
    return answer(dependencies.set(dependent, Versions.wanted(ifMatch), needs));
  }

  private static Need need(@Nullable WantedGroup group) {
    WantedGroup wanted = given(group, "/groups");
    return new Need(
        given(wanted.getName(), "/groups/name"),
        given(wanted.getMinUp(), "/groups/minUp"),
        given(wanted.getProviders(), "/groups/providers").stream()
            .map(DependencyController::ref)
            .toList());
  }

  private static Ref ref(@Nullable WantedProvider provider) {
    WantedProvider wanted = given(provider, "/groups/providers");
    return new Ref(
        Type.valueOf(given(wanted.getType(), "/groups/providers/type").name()),
        given(wanted.getId(), "/groups/providers/id"));
  }

  private static <T> T given(@Nullable T value, String pointer) {
    if (value == null) {
      throw Problems.invalid(pointer, "must be given");
    }
    return value;
  }

  static NetworkNode shown(Node node) {
    return new NetworkNode(
        NodeType.valueOf(node.type().name()), node.id(), node.name(), node.kind());
  }

  private static ResponseEntity<Dependencies> answer(Held held) {
    return ResponseEntity.ok()
        .eTag(Versions.tag(held.version()))
        .body(
            new Dependencies(
                held.groups().stream()
                    .map(
                        group ->
                            new DependencyGroup(
                                group.id(),
                                group.name(),
                                group.minUp(),
                                group.providers().stream()
                                    .map(DependencyController::shown)
                                    .toList()))
                    .toList(),
                held.version()));
  }
}
