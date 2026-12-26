package dev.faultline.intake.application;

import dev.faultline.intake.domain.EngineId;
import dev.faultline.intake.domain.EngineOwner;
import java.util.Optional;

public interface OwnerStore {

  Optional<EngineOwner> find(EngineId engine);
}
