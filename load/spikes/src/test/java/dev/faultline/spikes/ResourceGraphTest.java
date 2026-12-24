package dev.faultline.spikes;

import static org.assertj.core.api.Assertions.assertThat;

import dev.faultline.spikes.ResourceGraph.Relation;
import java.util.BitSet;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

class ResourceGraphTest {

  private static final int DEPTH = 8;

  @Test
  void answersEqualASlowWalkOverTheListOfRelations() {
    SampleNetwork network = SampleNetwork.layered(20_261_224, 60_000, 3_000);
    ResourceGraph graph = network.graph();
    Random random = new Random(7);

    assertThat(network.resources()).isEqualTo(30_000);
    assertThat(network.relations()).hasSize(60_000);
    int causes = 0;
    for (int query = 0; query < 200; query++) {
      int resource = random.nextInt(network.resources());
      Map<Integer, Integer> found = graph.activeCauses(resource, network.active(), DEPTH);
      assertThat(found).isEqualTo(slowWalk(network, resource));
      causes += found.size();
    }
    assertThat(causes).isPositive();
  }

  @Test
  void ringOfAllResourcesEndsAtTheDepthLimit() {
    SampleNetwork ring = SampleNetwork.ring(30_000);

    assertThat(ring.graph().activeCauses(29_997, ring.active(), DEPTH))
        .containsExactlyInAnyOrderEntriesOf(
            Map.of(29_998, 1, 29_999, 2, 0, 3, 1, 4, 2, 5, 3, 6, 4, 7, 5, 8));
  }

  @Test
  void resourceIsNotItsOwnCauseInACycle() {
    SampleNetwork ring = SampleNetwork.ring(3);

    assertThat(ring.graph().activeCauses(0, ring.active(), DEPTH)).isEqualTo(Map.of(1, 1, 2, 2));
  }

  private static Map<Integer, Integer> slowWalk(SampleNetwork network, int start) {
    Map<Integer, Integer> causes = new TreeMap<>();
    BitSet active = network.active();
    Set<Integer> seen = new HashSet<>(Set.of(start));
    Set<Integer> border = Set.of(start);
    for (int steps = 1; steps <= DEPTH; steps++) {
      Set<Integer> from = border;
      List<Relation> outgoing =
          network.relations().stream()
              .filter(relation -> from.contains(relation.resource()))
              .toList();
      border =
          outgoing.stream()
              .map(Relation::dependsOn)
              .filter(next -> !seen.contains(next))
              .collect(Collectors.toSet());
      seen.addAll(border);
      for (int next : border) {
        if (active.get(next)) {
          causes.put(next, steps);
        }
      }
    }
    return causes;
  }
}
