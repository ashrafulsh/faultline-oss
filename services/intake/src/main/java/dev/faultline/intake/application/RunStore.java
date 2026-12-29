package dev.faultline.intake.application;

import java.time.Instant;
import java.util.UUID;

public interface RunStore {

  SpoolPosition position(String instance);

  void begin(UUID run, String instance, Instant started, Instant listening);

  void close(UUID run, Instant at);
}
