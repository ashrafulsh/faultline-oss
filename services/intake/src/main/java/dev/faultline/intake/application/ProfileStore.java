package dev.faultline.intake.application;

import dev.faultline.intake.domain.Binding.Generation;
import dev.faultline.intake.domain.CredentialProfile;
import dev.faultline.intake.domain.Login;
import dev.faultline.intake.domain.Passphrases;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

public interface ProfileStore {

  record Used(Login login, @Nullable String nextUser) {}

  List<CredentialProfile> page(Position after, int most);

  Optional<CredentialProfile> find(UUID id);

  Optional<CredentialProfile> lock(UUID id);

  Optional<Used> use(UUID id);

  void hold(Collection<UUID> ids);

  void add(UUID tenant, CredentialProfile profile, Passphrases passphrases);

  void replace(UUID tenant, CredentialProfile profile, Optional<Passphrases> passphrases);

  void startRotation(
      UUID tenant, CredentialProfile profile, Passphrases passphrases, Instant until);

  void endRotation(UUID tenant, CredentialProfile profile, Generation kept);

  void forgetKeys(UUID id);

  void remove(UUID id);
}
