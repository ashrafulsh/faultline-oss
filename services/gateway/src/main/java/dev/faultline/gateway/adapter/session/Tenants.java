package dev.faultline.gateway.adapter.session;

import dev.faultline.platform.tenancy.Tenant;
import dev.faultline.platform.web.Problems;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.http.HttpStatus;

@ConfigurationProperties("faultline")
record Tenants(List<Tenant> tenants) {

  Tenant active(String id) {
    Tenant tenant =
        tenants.stream()
            .filter(known -> known.id().toString().equals(id))
            .findFirst()
            .orElseThrow(
                () ->
                    Problems.refusal(
                        HttpStatus.FORBIDDEN,
                        "tenant-unknown",
                        "This login belongs to no operator of this installation."));
    if (tenant.status() == Tenant.Status.SUSPENDED) {
      throw Problems.refusal(
          HttpStatus.FORBIDDEN, "tenant-suspended", tenant.name() + " is suspended.");
    }
    return tenant;
  }
}
