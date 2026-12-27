package dev.faultline.intake.application;

import dev.faultline.intake.domain.EngineClock;
import dev.faultline.intake.domain.EngineId;
import java.util.Optional;

public interface DeviceClocks {

  Optional<EngineClock> of(EngineId engine);

  void forget(EngineId engine);
}
