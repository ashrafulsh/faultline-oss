package dev.faultline.intake.adapter.in.ves;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

final class BodyRoom {

  static final int PART = 64 * 1024;

  private static final int MOST = 256;
  private static final int MOST_OF_AN_OPERATOR = 64;

  private final Map<UUID, Integer> taken = new HashMap<>();
  private int all;

  synchronized boolean take(UUID operator, int parts) {
    int theirs = taken.getOrDefault(operator, 0) + parts;
    if (theirs > MOST_OF_AN_OPERATOR || all + parts > MOST) {
      return false;
    }
    taken.put(operator, theirs);
    all += parts;
    return true;
  }

  synchronized void giveBack(UUID operator, int parts) {
    taken.computeIfPresent(operator, (id, theirs) -> theirs > parts ? theirs - parts : null);
    all -= parts;
  }

  synchronized int operators() {
    return taken.size();
  }
}
