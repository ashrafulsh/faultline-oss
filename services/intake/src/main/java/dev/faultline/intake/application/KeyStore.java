package dev.faultline.intake.application;

import dev.faultline.intake.domain.EngineId;
import dev.faultline.intake.domain.LocalKeys;
import java.util.Collection;
import java.util.UUID;

public interface KeyStore {

  record Made(UUID profile, int profileVersion, EngineId engine, String user, LocalKeys keys) {}

  void keep(UUID tenant, Collection<Made> made);
}
