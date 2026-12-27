package dev.faultline.intake.application;

import dev.faultline.intake.domain.EngineClock;
import dev.faultline.intake.domain.EngineId;
import java.util.Map;
import java.util.UUID;

public interface ClockStore {

  record Heard(UUID source, EngineClock clock) {}

  void keep(UUID tenant, Map<EngineId, Heard> heard);

  void forget(EngineId engine);
}
