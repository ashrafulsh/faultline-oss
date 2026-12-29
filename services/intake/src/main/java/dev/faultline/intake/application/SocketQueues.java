package dev.faultline.intake.application;

import java.time.Instant;

public interface SocketQueues {

  void watch(int port, FairRoom room);

  Instant emptyAt();

  long drops();
}
