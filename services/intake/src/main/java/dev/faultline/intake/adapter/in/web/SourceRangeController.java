package dev.faultline.intake.adapter.in.web;

import dev.faultline.intake.adapter.in.web.generated.AddressRanges;
import dev.faultline.intake.adapter.in.web.generated.TenantSourceRangesApi;
import dev.faultline.intake.domain.AddressRange;
import dev.faultline.platform.identity.Permission;
import dev.faultline.platform.identity.PlatformEndpoint;
import dev.faultline.platform.identity.RequiresPermission;
import dev.faultline.platform.tenancy.TenantContext;
import dev.faultline.platform.web.Problems;
import dev.faultline.platform.web.Versions;
import java.util.List;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RestController;

@RestController
class SourceRangeController implements TenantSourceRangesApi {

  private final dev.faultline.intake.application.AddressRanges ranges;

  SourceRangeController(dev.faultline.intake.application.AddressRanges ranges) {
    this.ranges = ranges;
  }

  @Override
  @PlatformEndpoint
  @RequiresPermission(Permission.TENANT_MANAGE)
  public ResponseEntity<AddressRanges> getTenantSourceRanges(UUID tenantId) {
    return answer(TenantContext.call(tenantId, ranges::ofThisTenant));
  }

  @Override
  @PlatformEndpoint
  @RequiresPermission(Permission.TENANT_MANAGE)
  public ResponseEntity<AddressRanges> replaceTenantSourceRanges(
      String ifMatch, UUID tenantId, AddressRanges body) {
    if (body.getRanges() == null) {
      throw Problems.invalid("/ranges", "ranges must be a list");
    }
    int tag = Versions.wanted(ifMatch);
    return answer(TenantContext.call(tenantId, () -> ranges.replace(tag, body.getRanges())));
  }

  private static ResponseEntity<AddressRanges> answer(List<AddressRange> ranges) {
    return ResponseEntity.ok()
        .eTag(Versions.tag(AddressRange.tag(ranges)))
        .body(new AddressRanges(ranges.stream().map(AddressRange::toString).toList()));
  }
}
