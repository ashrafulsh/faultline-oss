package dev.faultline.intake.adapter.in.web;

import dev.faultline.intake.adapter.in.web.generated.AuthProtocol;
import dev.faultline.intake.adapter.in.web.generated.CredentialProfile;
import dev.faultline.intake.adapter.in.web.generated.CredentialProfileChange;
import dev.faultline.intake.adapter.in.web.generated.CredentialProfilePage;
import dev.faultline.intake.adapter.in.web.generated.CredentialProfilesApi;
import dev.faultline.intake.adapter.in.web.generated.CredentialRotation;
import dev.faultline.intake.adapter.in.web.generated.KeyExtension;
import dev.faultline.intake.adapter.in.web.generated.LoginGeneration;
import dev.faultline.intake.adapter.in.web.generated.NewCredentialProfile;
import dev.faultline.intake.adapter.in.web.generated.NewCredentialRotation;
import dev.faultline.intake.adapter.in.web.generated.PrivacyProtocol;
import dev.faultline.intake.application.Position;
import dev.faultline.intake.application.Profiles;
import dev.faultline.intake.application.Rotations;
import dev.faultline.intake.application.SeenUsers;
import dev.faultline.intake.domain.Binding.Generation;
import dev.faultline.intake.domain.Login;
import dev.faultline.intake.domain.Passphrases;
import dev.faultline.intake.domain.Rotation;
import dev.faultline.platform.identity.Permission;
import dev.faultline.platform.identity.RequiresPermission;
import dev.faultline.platform.web.Pages;
import dev.faultline.platform.web.Versions;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RestController;

@RestController
class CredentialProfileController implements CredentialProfilesApi {

  private final Profiles profiles;
  private final Rotations rotations;
  private final SeenUsers users;

  CredentialProfileController(Profiles profiles, Rotations rotations, SeenUsers users) {
    this.profiles = profiles;
    this.rotations = rotations;
    this.users = users;
  }

  @Override
  @RequiresPermission(Permission.CREDENTIAL_MANAGE)
  public ResponseEntity<CredentialProfilePage> listCredentialProfiles(
      Integer limit, @Nullable String cursor) {
    Pages<dev.faultline.intake.domain.CredentialProfile> page =
        Pages.of(
            profiles.page(
                Pages.after(cursor, Position.START, Fields::position), Pages.oneMoreThan(limit)),
            limit,
            last -> Pages.placeOf(last.login().name(), last.id()));
    return ResponseEntity.ok(
        new CredentialProfilePage(
            page.items().stream().map(CredentialProfileController::shown).toList(),
            page.nextCursor()));
  }

  @Override
  @RequiresPermission(Permission.CREDENTIAL_MANAGE)
  public ResponseEntity<CredentialProfile> createCredentialProfile(
      String idempotencyKey, NewCredentialProfile body) {
    return answer(
        HttpStatus.CREATED,
        profiles.create(
            login(
                body.getName(),
                body.getUserName(),
                body.getAuthProtocol(),
                body.getPrivacyProtocol(),
                body.getKeyExtension()),
            new Passphrases(body.getAuthPassphrase(), body.getPrivacyPassphrase())));
  }

  @Override
  @RequiresPermission(Permission.CREDENTIAL_MANAGE)
  public ResponseEntity<CredentialProfile> getCredentialProfile(UUID id) {
    return answer(HttpStatus.OK, profiles.get(id));
  }

  @Override
  @RequiresPermission(Permission.CREDENTIAL_MANAGE)
  public ResponseEntity<CredentialProfile> replaceCredentialProfile(
      String ifMatch, UUID id, CredentialProfileChange body) {
    return answer(
        HttpStatus.OK,
        profiles.change(
            id,
            Versions.wanted(ifMatch),
            login(
                body.getName(),
                body.getUserName(),
                body.getAuthProtocol(),
                body.getPrivacyProtocol(),
                body.getKeyExtension()),
            new Passphrases(body.getAuthPassphrase(), body.getPrivacyPassphrase())));
  }

  @Override
  @RequiresPermission(Permission.CREDENTIAL_MANAGE)
  public ResponseEntity<Void> removeCredentialProfile(String ifMatch, UUID id) {
    profiles.remove(id, Versions.wanted(ifMatch));
    return ResponseEntity.noContent().build();
  }

  @Override
  @RequiresPermission(Permission.CREDENTIAL_MANAGE)
  public ResponseEntity<CredentialProfile> startCredentialRotation(
      String idempotencyKey, UUID id, NewCredentialRotation body) {
    return answer(
        HttpStatus.CREATED,
        rotations.start(
            id,
            body.getUserName(),
            new Passphrases(body.getAuthPassphrase(), body.getPrivacyPassphrase())));
  }

  @Override
  @RequiresPermission(Permission.CREDENTIAL_MANAGE)
  public ResponseEntity<Void> endCredentialRotation(
      String ifMatch, UUID id, LoginGeneration keep, Boolean lockOut) {
    users.keep();
    rotations.end(id, Versions.wanted(ifMatch), Generation.valueOf(keep.name()), lockOut);
    return ResponseEntity.noContent().build();
  }

  private static Login login(
      @Nullable String name,
      @Nullable String user,
      @Nullable AuthProtocol auth,
      @Nullable PrivacyProtocol privacy,
      @Nullable KeyExtension extension) {
    return new Login(
        name,
        user,
        Fields.same(dev.faultline.intake.domain.AuthProtocol.class, auth),
        Fields.same(dev.faultline.intake.domain.PrivacyProtocol.class, privacy),
        Fields.same(dev.faultline.intake.domain.KeyExtension.class, extension));
  }

  private static ResponseEntity<CredentialProfile> answer(
      HttpStatus status, dev.faultline.intake.domain.CredentialProfile profile) {
    return ResponseEntity.status(status).eTag(Versions.tag(profile.version())).body(shown(profile));
  }

  private static CredentialProfile shown(dev.faultline.intake.domain.CredentialProfile profile) {
    Login login = profile.login();
    Rotation rotation = profile.rotation();
    return new CredentialProfile(
        profile.id(),
        login.name(),
        login.userName(),
        AuthProtocol.valueOf(login.authProtocol().name()),
        PrivacyProtocol.valueOf(login.privacyProtocol().name()),
        KeyExtension.valueOf(login.keyExtension().name()),
        true,
        profile.inUse(),
        rotation == null
            ? null
            : new CredentialRotation(
                rotation.userName(), rotation.until(), rotation.sources(), rotation.seenSources()),
        profile.version(),
        profile.createdAt(),
        profile.updatedAt());
  }
}
