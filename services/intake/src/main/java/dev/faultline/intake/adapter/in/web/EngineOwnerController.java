package dev.faultline.intake.adapter.in.web;

import dev.faultline.intake.adapter.in.web.generated.EngineOwner;
import dev.faultline.intake.adapter.in.web.generated.EngineOwnersApi;
import dev.faultline.intake.application.EngineOwners;
import dev.faultline.intake.domain.EngineId;
import dev.faultline.platform.identity.Permission;
import dev.faultline.platform.identity.PlatformEndpoint;
import dev.faultline.platform.identity.RequiresPermission;
import dev.faultline.platform.web.Problems;
import dev.faultline.platform.web.Versions;
import java.util.regex.Pattern;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RestController;

@RestController
class EngineOwnerController implements EngineOwnersApi {

  private static final Pattern REASON = Pattern.compile("\\P{Cntrl}{5,300}");

  private final EngineOwners owners;

  EngineOwnerController(EngineOwners owners) {
    this.owners = owners;
  }

  @Override
  @PlatformEndpoint
  @RequiresPermission(Permission.QUARANTINE_MANAGE)
  public ResponseEntity<EngineOwner> findEngineOwner(String engineId) {
    dev.faultline.intake.domain.EngineOwner owner = owners.of(engine(engineId));
    return ResponseEntity.ok()
        .eTag(Versions.tag(owner.tag()))
        .body(
            new EngineOwner(
                owner.engine().hex(),
                owner.tenant(),
                owner.source(),
                owner.createdAt(),
                owner.firstAuthenticatedAt()));
  }

  @Override
  @PlatformEndpoint
  @RequiresPermission(Permission.QUARANTINE_MANAGE)
  public ResponseEntity<Void> removeEngineOwner(String ifMatch, String reason, String engineId) {
    if (reason.isBlank() || !REASON.matcher(reason).matches()) {
      throw Problems.invalid("/reason", "reason must have 5 to 300 characters in one line");
    }
    owners.remove(engine(engineId), Versions.wanted(ifMatch), reason.strip());
    return ResponseEntity.noContent().build();
  }

  private static EngineId engine(String hex) {
    EngineId engine = new EngineId(hex);
    if (!engine.isGood()) {
      throw Problems.invalid(
          "/engineId", "engineId must have 10 to 64 hex digits, not only 0 or F");
    }
    return engine;
  }
}
