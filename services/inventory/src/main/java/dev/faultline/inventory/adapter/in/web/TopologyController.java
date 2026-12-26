package dev.faultline.inventory.adapter.in.web;

import dev.faultline.inventory.adapter.in.web.generated.NodeType;
import dev.faultline.inventory.adapter.in.web.generated.TopologyApi;
import dev.faultline.inventory.adapter.in.web.generated.TopologyEdge;
import dev.faultline.inventory.adapter.in.web.generated.TopologyGraph;
import dev.faultline.inventory.adapter.in.web.generated.TopologyNode;
import dev.faultline.inventory.application.Topology;
import dev.faultline.inventory.domain.Graph;
import dev.faultline.inventory.domain.Node.Ref;
import dev.faultline.inventory.domain.Node.Type;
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
  private final MeterRegistry metrics;

  TopologyController(Topology topology, MeterRegistry metrics) {
    this.topology = topology;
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
