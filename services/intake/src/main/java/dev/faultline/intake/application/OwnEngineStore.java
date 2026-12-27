package dev.faultline.intake.application;

import dev.faultline.intake.domain.EngineId;
import dev.faultline.intake.domain.OwnEngine;

public interface OwnEngineStore {

  OwnEngine start(String instance, EngineId ifNew);

  boolean has(EngineId engine);
}
