package dev.faultline.intake.application;

import java.time.Instant;
import java.util.function.Supplier;

record SeenEmpty(Supplier<Instant> last) implements SocketQueues {

  @Override
  public void watch(int port, FairRoom room) {}

  @Override
  public long drops() {
    return 0;
  }

  @Override
  public Instant emptyAt() {
    return last.get();
  }
}
