package dev.faultline.inventory.adapter.in.web;

import dev.faultline.inventory.adapter.in.web.generated.MapLink;
import dev.faultline.inventory.adapter.in.web.generated.MapNode;
import dev.faultline.inventory.adapter.in.web.generated.NodeType;
import dev.faultline.inventory.adapter.in.web.generated.RegionMap;
import dev.faultline.inventory.adapter.in.web.generated.TopologyApi;
import dev.faultline.inventory.adapter.in.web.generated.TopologyEdge;
import dev.faultline.inventory.adapter.in.web.generated.TopologyGraph;
import dev.faultline.inventory.adapter.in.web.generated.TopologyNode;
import dev.faultline.inventory.application.Maps;
import dev.faultline.inventory.application.Topology;
import dev.faultline.inventory.domain.Graph;
import dev.faultline.inventory.domain.Node.Ref;
import dev.faultline.inventory.domain.Node.Type;
import dev.faultline.inventory.domain.Plan;
import dev.faultline.inventory.domain.RegionMap.Level;
import dev.faultline.platform.identity.Permission;
import dev.faultline.platform.identity.RequiresPermission;
import dev.faultline.platform.web.Problems;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RestController;

@RestController
class TopologyController implements TopologyApi {

  private final Topology topology;
  private final Maps maps;
  private final MeterRegistry metrics;

  TopologyController(Topology topology, Maps maps, MeterRegistry metrics) {
    this.topology = topology;
    this.maps = maps;
    this.metrics = metrics;
  }

  @Override
  @RequiresPermission(Permission.INVENTORY_READ)
  public ResponseEntity<TopologyGraph> getTopology(
      String direction, NodeType type, UUID id, Integer depth) {
    Graph.Direction way =
        Graph.Direction.of(direction)
            .orElseThrow(() -> Problems.invalid("/direction", "must be upstream or downstream"));
    Timer.Sample time = Timer.start(metrics);
    Graph graph = topology.around(new Ref(Type.valueOf(type.name()), id), way, depth);
    time.stop(metrics.timer("faultline.topology.query", "direction", direction));
    return ResponseEntity.ok(shown(graph));
  }

  @Override
  @RequiresPermission(Permission.INVENTORY_READ)
  public ResponseEntity<RegionMap> getRegionMap(String region, String level) {
    if (!Plan.isName(region)) {
      throw Problems.invalid("/region", "must be the name of a region");
    }
    Level wanted =
        Level.of(level).orElseThrow(() -> Problems.invalid("/level", "must be site or element"));
    return ResponseEntity.ok(shown(maps.of(region, wanted)));
  }

  private static RegionMap shown(dev.faultline.inventory.domain.RegionMap map) {
    return new RegionMap(
        map.regionId(),
        map.region(),
        RegionMap.LevelEnum.valueOf(map.level().name()),
        map.isGrouped(),
        map.spots().stream()
            .map(
                spot ->
                    new MapNode(
                        spot.id(),
                        spot.name(),
                        spot.role() == null ? null : MapNode.RoleEnum.valueOf(spot.role().name()),
                        spot.elements(),
                        spot.point().x(),
                        spot.point().y()))
            .toList(),
        map.links().stream()
            .map(link -> new MapLink(link.from(), link.to(), link.lines()))
            .toList());
  }

  private static TopologyGraph shown(Graph graph) {
    return new TopologyGraph(
        DependencyController.shown(graph.start()),
        graph.nodes().stream()
            .map(
                step ->
                    new TopologyNode(
                        NodeType.valueOf(step.node().type().name()),
                        step.node().id(),
                        step.node().name(),
                        step.node().kind(),
                        step.level()))
            .toList(),
        graph.edges().stream()
            .map(
                edge ->
                    new TopologyEdge(
                        edge.dependent(),
                        edge.provider(),
                        TopologyEdge.ReasonEnum.valueOf(edge.reason()),
                        edge.groupId(),
                        edge.minUp()))
            .toList(),
        graph.depth(),
        graph.cut() != null,
        graph.cut() == null ? null : TopologyGraph.ReasonEnum.valueOf(graph.cut().name()),
        graph.topoVersion());
  }
}
