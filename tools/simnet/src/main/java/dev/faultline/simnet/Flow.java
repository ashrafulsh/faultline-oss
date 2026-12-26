package dev.faultline.simnet;

final class Flow {

  private static final long END_OF_32 = 1L << 32;

  private long octets;
  private long perSecond;
  private long since;

  Flow(long octets, long perSecond) {
    this.octets = octets;
    this.perSecond = perSecond;
  }

  synchronized long at(long second) {
    return octets + perSecond * (second - since);
  }

  synchronized void run(long newPerSecond, long second) {
    octets = at(second);
    since = second;
    perSecond = newPerSecond;
  }

  synchronized void reset(long second) {
    octets = 0;
    since = second;
  }

  synchronized void endWithin(long seconds, long second) {
    long left = END_OF_32 - Math.floorMod(at(second), END_OF_32);
    run(Math.ceilDiv(left, seconds), second);
  }
}
