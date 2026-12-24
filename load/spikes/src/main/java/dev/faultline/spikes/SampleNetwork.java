package dev.faultline.spikes;

import dev.faultline.spikes.ResourceGraph.Relation;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;
import java.util.Random;

record SampleNetwork(int resources, List<Relation> relations, BitSet active) {

  private static final int[] SIZE_OF_LEVEL = {10, 90, 900, 4_000, 25_000};
  private static final int CYCLES = 50;
  private static final int CYCLE_LENGTH = 4;

  static SampleNetwork layered(long seed, int relationCount, int activeCount) {
    Random random = new Random(seed);
    List<Relation> relations = new ArrayList<>(relationCount);
    int first = SIZE_OF_LEVEL[0];
    int above = 0;
    for (int level = 1; level < SIZE_OF_LEVEL.length; level++) {
      for (int resource = first; resource < first + SIZE_OF_LEVEL[level]; resource++) {
        relations.add(new Relation(resource, above + random.nextInt(first - above)));
      }
      above = first;
      first += SIZE_OF_LEVEL[level];
    }
    int resources = first;
    for (int cycle = 0; cycle < CYCLES; cycle++) {
      int start = SIZE_OF_LEVEL[0] + SIZE_OF_LEVEL[1] + cycle * CYCLE_LENGTH;
      for (int step = 0; step < CYCLE_LENGTH; step++) {
        relations.add(new Relation(start + step, start + (step + 1) % CYCLE_LENGTH));
      }
    }
    while (relations.size() < relationCount) {
      int resource = SIZE_OF_LEVEL[0] + random.nextInt(resources - SIZE_OF_LEVEL[0]);
      relations.add(new Relation(resource, random.nextInt(resource)));
    }
    BitSet active = new BitSet(resources);
    while (active.cardinality() < activeCount) {
      active.set(random.nextInt(resources));
    }
    return new SampleNetwork(resources, relations, active);
  }

  static SampleNetwork ring(int resources) {
    List<Relation> relations = new ArrayList<>(resources);
    for (int resource = 0; resource < resources; resource++) {
      relations.add(new Relation(resource, (resource + 1) % resources));
    }
    BitSet active = new BitSet(resources);
    active.set(0, resources);
    return new SampleNetwork(resources, relations, active);
  }

  ResourceGraph graph() {
    return new ResourceGraph(resources, relations);
  }
}
