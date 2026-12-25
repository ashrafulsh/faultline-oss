package dev.faultline.inventory.config;

import dev.faultline.inventory.application.Tenants;
import dev.faultline.inventory.domain.NewTenant;
import dev.faultline.inventory.domain.Tenant.Status;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

@Component
class FirstTenants implements ApplicationRunner {

  private final ConfiguredTenants configured;
  private final Tenants tenants;

  FirstTenants(ConfiguredTenants configured, Tenants tenants) {
    this.configured = configured;
    this.tenants = tenants;
  }

  @Override
  public void run(ApplicationArguments arguments) {
    configured
        .tenants()
        .forEach(
            tenant ->
                tenants.keep(
                    tenant.id(),
                    NewTenant.of(tenant.slug(), tenant.name(), tenant.zone()),
                    Status.valueOf(tenant.status().name())));
  }
}
