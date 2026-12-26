package dev.faultline.intake.application;

import dev.faultline.intake.domain.EngineId;
import dev.faultline.intake.domain.EngineOwner;
import dev.faultline.platform.tenancy.TenantContext;
import dev.faultline.platform.web.Problems;
import dev.faultline.platform.web.Versions;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

@Component
public class EngineOwners {

  private final OwnerStore store;
  private final Sources sources;

  EngineOwners(OwnerStore store, Sources sources) {
    this.store = store;
    this.sources = sources;
  }

  public EngineOwner of(EngineId engine) {
    return store
        .find(engine)
        .orElseThrow(
            () ->
                Problems.refusal(
                    HttpStatus.NOT_FOUND, "engine-not-found", "No source has this engine ID."));
  }

  public void remove(EngineId engine, int tag, String reason) {
    EngineOwner owner = of(engine);
    if (owner.tag() != tag) {
      throw Versions.changedMeanwhile();
    }
    TenantContext.run(owner.tenant(), () -> sources.release(owner, reason));
  }
}
