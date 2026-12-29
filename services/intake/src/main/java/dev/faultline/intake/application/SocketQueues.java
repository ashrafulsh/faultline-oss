package dev.faultline.intake.application;

import java.time.Instant;

public interface SocketQueues {

  void watch(int port);

  Instant emptyAt();

  long drops();
}
