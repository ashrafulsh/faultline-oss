package dev.faultline.intake.application;

import dev.faultline.platform.tenancy.TenantContext;
import dev.faultline.platform.tenancy.TenantDirectory;
import dev.faultline.platform.web.Problems;
import dev.faultline.platform.web.Problems.FieldError;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

@Component
class LegacySnmp {

  private static final String REFUSAL =
      "Version 2c and SHA-1 are switched off for this operator. See the setting allowLegacySnmp.";

  private final TenantDirectory tenants;

  LegacySnmp(TenantDirectory tenants) {
    this.tenants = tenants;
  }

  void require(String pointer) {
    if (!tenants.isOn(TenantContext.current().orElseThrow(), "allowLegacySnmp")) {
      throw Problems.refusal(
          HttpStatus.UNPROCESSABLE_CONTENT,
          "legacy-snmp-off",
          REFUSAL,
          List.of(new FieldError(pointer, REFUSAL)));
    }
  }
}
