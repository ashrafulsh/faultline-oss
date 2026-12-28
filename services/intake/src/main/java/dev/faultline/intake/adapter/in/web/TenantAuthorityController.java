package dev.faultline.intake.adapter.in.web;

import dev.faultline.intake.adapter.in.web.generated.AuthorityProof;
import dev.faultline.intake.adapter.in.web.generated.NewTenantCa;
import dev.faultline.intake.adapter.in.web.generated.TenantCa;
import dev.faultline.intake.adapter.in.web.generated.TenantCaList;
import dev.faultline.intake.adapter.in.web.generated.TenantCaState;
import dev.faultline.intake.adapter.in.web.generated.TenantCasApi;
import dev.faultline.intake.application.Authorities;
import dev.faultline.intake.domain.TenantAuthority;
import dev.faultline.platform.identity.Permission;
import dev.faultline.platform.identity.RequiresPermission;
import dev.faultline.platform.web.Versions;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RestController;

@RestController
class TenantAuthorityController implements TenantCasApi {

  private final Authorities authorities;

  TenantAuthorityController(Authorities authorities) {
    this.authorities = authorities;
  }

  @Override
  @RequiresPermission(Permission.CREDENTIAL_MANAGE)
  public ResponseEntity<TenantCaList> listTenantCas() {
    return ResponseEntity.ok(
        new TenantCaList(
            authorities.all().stream().map(TenantAuthorityController::shown).toList()));
  }

  @Override
  @RequiresPermission(Permission.CREDENTIAL_MANAGE)
  public ResponseEntity<TenantCa> createTenantCa(String idempotencyKey, NewTenantCa body) {
    return answer(HttpStatus.CREATED, authorities.create(body.getName(), body.getCertificate()));
  }

  @Override
  @RequiresPermission(Permission.CREDENTIAL_MANAGE)
  public ResponseEntity<TenantCa> verifyTenantCa(
      String idempotencyKey, UUID id, AuthorityProof body) {
    return answer(HttpStatus.OK, authorities.prove(id, body.getCertificate()));
  }

  @Override
  @RequiresPermission(Permission.CREDENTIAL_MANAGE)
  public ResponseEntity<Void> removeTenantCa(String ifMatch, UUID id) {
    authorities.remove(id, Versions.wanted(ifMatch));
    return ResponseEntity.noContent().build();
  }

  private static ResponseEntity<TenantCa> answer(HttpStatus status, TenantAuthority authority) {
    return ResponseEntity.status(status)
        .eTag(Versions.tag(authority.version()))
        .body(shown(authority));
  }

  private static TenantCa shown(TenantAuthority authority) {
    return new TenantCa(
        authority.id(),
        authority.name(),
        authority.certificate().getSubjectX500Principal().getName(),
        authority.fingerprint(),
        TenantCaState.valueOf(authority.state().name()),
        authority.challenge(),
        authority.challengeUntil(),
        authority.notAfter(),
        authority.sources(),
        authority.version(),
        authority.createdAt(),
        authority.updatedAt());
  }
}
