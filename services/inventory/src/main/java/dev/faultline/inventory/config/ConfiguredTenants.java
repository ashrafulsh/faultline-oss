package dev.faultline.inventory.config;

import dev.faultline.platform.tenancy.Tenant;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("faultline")
record ConfiguredTenants(List<Tenant> tenants) {}
