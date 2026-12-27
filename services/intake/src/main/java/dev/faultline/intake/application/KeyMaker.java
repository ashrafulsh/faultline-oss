package dev.faultline.intake.application;

import dev.faultline.intake.domain.EngineId;
import dev.faultline.intake.domain.LocalKeys;
import dev.faultline.intake.domain.Login;
import dev.faultline.intake.domain.Passphrases;

public interface KeyMaker {

  LocalKeys make(Login login, Passphrases passphrases, EngineId engine);
}
