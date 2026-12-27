package dev.faultline.intake.application;

import dev.faultline.intake.domain.EngineId;
import dev.faultline.intake.domain.LocalKeys;
import java.util.Collection;
import java.util.UUID;

public interface KeyStore {

  record Made(UUID binding, UUID profile, int profileVersion, EngineId engine, LocalKeys keys) {}

  void keep(UUID tenant, Collection<Made> made);
}
