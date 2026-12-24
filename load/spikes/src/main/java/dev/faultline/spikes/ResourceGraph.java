package dev.faultline.spikes;

import java.util.Arrays;
import java.util.BitSet;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

final class ResourceGraph {

  record Relation(int resource, int dependsOn) {}

  private final int[][] upstream;
  private final int[] seenInSearch;
  private final int[] queue;
  private int search;

  ResourceGraph(int resources, List<Relation> relations) {
    int[] sizes = new int[resources];
    relations.forEach(relation -> sizes[relation.resource()]++);
    upstream = Arrays.stream(sizes).mapToObj(int[]::new).toArray(int[][]::new);
    int[] filled = new int[resources];
    for (Relation relation : relations) {
      upstream[relation.resource()][filled[relation.resource()]++] = relation.dependsOn();
    }
    seenInSearch = new int[resources];
    queue = new int[resources];
  }

  Map<Integer, Integer> activeCauses(int resource, BitSet active, int depth) {
    Map<Integer, Integer> stepsToCause = new TreeMap<>();
    search++;
    seenInSearch[resource] = search;
    queue[0] = resource;
    int read = 0;
    int written = 1;
    for (int steps = 1; steps <= depth && read < written; steps++) {
      for (int levelEnd = written; read < levelEnd; read++) {
        for (int next : upstream[queue[read]]) {
          if (seenInSearch[next] != search) {
            seenInSearch[next] = search;
            queue[written++] = next;
            if (active.get(next)) {
              stepsToCause.put(next, steps);
            }
          }
        }
      }
    }
    return stepsToCause;
  }
}
