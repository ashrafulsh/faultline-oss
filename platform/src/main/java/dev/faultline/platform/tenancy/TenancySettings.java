package dev.faultline.platform.tenancy;

import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("faultline")
record TenancySettings(List<Tenant> tenants) {}
