package dev.faultline.intake.application;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

public interface RunStore {

  Map<String, SpoolPosition> positions(String instance);

  void begin(UUID run, String instance, Instant started, Instant listening);

  void close(UUID run, Instant at);
}
