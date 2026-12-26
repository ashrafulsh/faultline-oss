package dev.faultline.simnet;

enum Role {
  CORE_ROUTER(2, 24),
  AGG_ROUTER(2, 2),
  ACCESS_ROUTER(1, 1);

  private static final long FAST = 100_000;
  private static final long NORMAL = 10_000;
  private static final long SLOW = 1_000;

  private final int layer;
  private final int uplinks;

  Role(int layer, int uplinks) {
    this.layer = layer;
    this.uplinks = uplinks;
  }

  long megabits(int port) {
    boolean isUplink = port <= uplinks;
    if (layer == 1) {
      return isUplink ? NORMAL : SLOW;
    }
    return isUplink ? FAST : NORMAL;
  }
}
