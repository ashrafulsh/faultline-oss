package dev.faultline.intake.application;

import dev.faultline.intake.domain.CredentialProfile;
import dev.faultline.intake.domain.Login;
import dev.faultline.intake.domain.Passphrases;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ProfileStore {

  List<CredentialProfile> page(Position after, int most);

  Optional<CredentialProfile> find(UUID id);

  Optional<CredentialProfile> lock(UUID id);

  Optional<Login> use(UUID id);

  void add(UUID tenant, CredentialProfile profile, Passphrases passphrases);

  void replace(UUID tenant, CredentialProfile profile, Optional<Passphrases> passphrases);

  void forgetKeys(UUID id);

  void remove(UUID id);
}
