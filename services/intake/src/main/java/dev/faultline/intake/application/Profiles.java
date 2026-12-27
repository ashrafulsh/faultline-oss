package dev.faultline.intake.application;

import dev.faultline.intake.domain.CredentialProfile;
import dev.faultline.intake.domain.Login;
import dev.faultline.intake.domain.Passphrases;
import dev.faultline.platform.Uuid7;
import dev.faultline.platform.audit.Audit;
import dev.faultline.platform.tenancy.TenantContext;
import dev.faultline.platform.web.Problems;
import dev.faultline.platform.web.Versions;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.ErrorResponseException;

@Component
@Transactional
public class Profiles {

  private static final String OBJECT = "credential-profile";

  private final ProfileStore store;
  private final LegacySnmp legacy;
  private final Audit audit;
  private final Clock clock;

  Profiles(ProfileStore store, LegacySnmp legacy, Audit audit, Clock clock) {
    this.store = store;
    this.legacy = legacy;
    this.audit = audit;
    this.clock = clock;
  }

  record Rekeyed(Login login, boolean rekeyed) {}

  @Transactional(readOnly = true)
  public List<CredentialProfile> page(Position after, int most) {
    return store.page(after, most);
  }

  @Transactional(readOnly = true)
  public CredentialProfile get(UUID id) {
    return store.find(id).orElseThrow(Profiles::notFound);
  }

  public CredentialProfile create(Login login, Passphrases passphrases) {
    refuse(login, passphrases, true);
    UUID tenant = TenantContext.current().orElseThrow();
    Instant now = now();
    CredentialProfile made = new CredentialProfile(Uuid7.at(now), login, null, false, 1, now, now);
    store.add(tenant, made, passphrases);
    audit.record("credential-profile.created", OBJECT, made.id().toString(), null, login, null);
    return made;
  }

  public CredentialProfile change(UUID id, int version, Login login, Passphrases passphrases) {
    refuse(login, passphrases, passphrases.areGiven());
    CredentialProfile before = expected(id, version);
    boolean isRekeyed = passphrases.areGiven();
    boolean isOther = isRekeyed || !login.named("").equals(before.login().named(""));
    if (before.rotation() != null && isOther) {
      throw Problems.refusal(
          HttpStatus.CONFLICT,
          "rotation-running",
          "This login is being changed, so only its name can change. End the rotation first.");
    }
    if (before.inUse() && isOther) {
      throw Problems.refusal(
          HttpStatus.CONFLICT,
          "in-use",
          "A source uses this profile, so only its name can change. Its devices would be locked out.");
    }
    if (login.equals(before.login()) && !isRekeyed) {
      return before;
    }
    CredentialProfile after =
        new CredentialProfile(
            id, login, before.rotation(), before.inUse(), version + 1, before.createdAt(), now());
    store.replace(
        TenantContext.current().orElseThrow(),
        after,
        isRekeyed ? Optional.of(passphrases) : Optional.empty());
    if (isOther) {
      store.forgetKeys(id);
    }
    audit.record(
        "credential-profile.changed",
        OBJECT,
        id.toString(),
        new Rekeyed(before.login(), false),
        new Rekeyed(login, isRekeyed),
        null);
    return after;
  }

  public void remove(UUID id, int version) {
    CredentialProfile before = expected(id, version);
    if (before.inUse()) {
      throw Problems.refusal(
          HttpStatus.CONFLICT, "in-use", "A source uses this profile. Remove it there first.");
    }
    store.remove(id);
    audit.record("credential-profile.removed", OBJECT, id.toString(), before.login(), null, null);
  }

  private void refuse(Login login, Passphrases passphrases, boolean hasPassphrases) {
    Map<String, String> faults = new LinkedHashMap<>(login.faults());
    if (hasPassphrases) {
      faults.putAll(passphrases.faults());
    }
    Problems.refuse(faults);
    if (login.isLegacy()) {
      legacy.require("/authProtocol");
    }
  }

  private CredentialProfile expected(UUID id, int version) {
    CredentialProfile profile = store.lock(id).orElseThrow(Profiles::notFound);
    if (profile.version() != version) {
      throw Versions.changedMeanwhile();
    }
    return profile;
  }

  static ErrorResponseException notFound() {
    return Problems.refusal(
        HttpStatus.NOT_FOUND, "profile-not-found", "There is no credential profile with this id.");
  }

  private Instant now() {
    return clock.instant().truncatedTo(ChronoUnit.MICROS);
  }
}
