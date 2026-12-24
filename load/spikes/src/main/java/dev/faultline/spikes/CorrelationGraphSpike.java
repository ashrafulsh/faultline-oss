package dev.faultline.spikes;

import java.time.Duration;
import java.util.Random;

final class CorrelationGraphSpike {

  private static final int DEPTH = 8;
  private static final int QUERIES = 5_000;
  private static final int ENOUGH_PER_SECOND = 2_000;
  private static final long MOST_HEAP_MIB = 200;
  private static final Duration LENGTH = Duration.ofSeconds(8);

  private CorrelationGraphSpike() {}

  static void run() {
    SampleNetwork network = SampleNetwork.layered(20_261_224, 60_000, 3_000);
    ResourceGraph graph = network.graph();
    int[] resources = new Random(7).ints(QUERIES, 0, network.resources()).toArray();
    measure(graph, network, resources);
    for (int run = 1; run <= 3; run++) {
      long perSecond = measure(graph, network, resources);
      long heap = usedHeapMib();
      new Report("S4")
          .value("run", run)
          .value("seconds", LENGTH.toSeconds())
          .expect("queriesPerSecond", perSecond, perSecond >= ENOUGH_PER_SECOND)
          .expect("heapMib", heap, heap < MOST_HEAP_MIB)
          .value("resources", network.resources())
          .value("relations", network.relations().size())
          .print();
    }
  }

  private static long measure(ResourceGraph graph, SampleNetwork network, int[] resources) {
    long started = System.nanoTime();
    long queries = 0;
    long causes = 0;
    while (System.nanoTime() - started < LENGTH.toNanos()) {
      for (int resource : resources) {
        causes += graph.activeCauses(resource, network.active(), DEPTH).size();
      }
      queries += resources.length;
    }
    if (causes == 0) {
      throw new IllegalStateException("no query found a cause");
    }
    return queries * 1_000_000_000 / (System.nanoTime() - started);
  }

  private static long usedHeapMib() {
    System.gc();
    Runtime runtime = Runtime.getRuntime();
    return (runtime.totalMemory() - runtime.freeMemory()) >> 20;
  }
}
