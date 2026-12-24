package dev.faultline.platform.identity;

import java.util.Arrays;
import java.util.Collection;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public enum Permission {
  INVENTORY_READ(
      "inventory:read",
      Map.of(
          Scope.TENANT,
          Set.of(
              "noc_operator",
              "noc_supervisor",
              "network_engineer",
              "service_manager",
              "tenant_admin",
              "auditor",
              "nbi_client"))),
  INVENTORY_WRITE("inventory:write", Map.of(Scope.TENANT, Set.of("network_engineer"))),
  DISCOVERY_RUN("discovery:run", Map.of(Scope.TENANT, Set.of("network_engineer", "tenant_admin"))),
  DISCREPANCY_RESOLVE("discrepancy:resolve", Map.of(Scope.TENANT, Set.of("network_engineer"))),
  ALARM_READ(
      "alarm:read",
      Map.of(
          Scope.TENANT,
          Set.of(
              "noc_operator",
              "noc_supervisor",
              "network_engineer",
              "service_manager",
              "tenant_admin",
              "auditor",
              "nbi_client"))),
  ALARM_ACK(
      "alarm:ack",
      Map.of(
          Scope.TENANT,
          Set.of("noc_operator", "noc_supervisor", "network_engineer", "nbi_client"))),
  ALARM_CLEAR(
      "alarm:clear",
      Map.of(
          Scope.TENANT,
          Set.of("noc_operator", "noc_supervisor", "network_engineer", "nbi_client"))),
  ALARM_FORCE_CLEAR("alarm:force-clear", Map.of(Scope.TENANT, Set.of("noc_supervisor"))),
  ALARM_SHELVE("alarm:shelve", Map.of(Scope.TENANT, Set.of("noc_supervisor", "network_engineer"))),
  GROUP_CORRECT(
      "group:correct",
      Map.of(Scope.TENANT, Set.of("noc_operator", "noc_supervisor", "network_engineer"))),
  RULE_MANAGE("rule:manage", Map.of(Scope.TENANT, Set.of("network_engineer"))),
  RULE_APPROVE(
      "rule:approve",
      Map.of(Scope.FOUR_EYES, Set.of("noc_supervisor", "network_engineer", "tenant_admin"))),
  SOURCE_MANAGE("source:manage", Map.of(Scope.TENANT, Set.of("network_engineer", "tenant_admin"))),
  CREDENTIAL_MANAGE("credential:manage", Map.of(Scope.TENANT, Set.of("tenant_admin"))),
  QUARANTINE_MANAGE("quarantine:manage", Map.of(Scope.PLATFORM, Set.of("platform_admin"))),
  PERF_READ(
      "perf:read",
      Map.of(
          Scope.TENANT,
          Set.of(
              "noc_operator",
              "noc_supervisor",
              "network_engineer",
              "service_manager",
              "tenant_admin",
              "auditor",
              "nbi_client"))),
  KPI_MANAGE("kpi:manage", Map.of(Scope.TENANT, Set.of("network_engineer"))),
  SERVICE_READ(
      "service:read",
      Map.of(
          Scope.TENANT,
          Set.of(
              "noc_operator",
              "noc_supervisor",
              "network_engineer",
              "service_manager",
              "tenant_admin",
              "auditor",
              "nbi_client"))),
  SLA_MANAGE("sla:manage", Map.of(Scope.TENANT, Set.of("service_manager"))),
  TICKET_READ(
      "ticket:read",
      Map.of(
          Scope.TENANT,
          Set.of(
              "noc_operator",
              "noc_supervisor",
              "network_engineer",
              "service_manager",
              "tenant_admin",
              "auditor",
              "nbi_client"))),
  TICKET_WRITE(
      "ticket:write",
      Map.of(
          Scope.TENANT,
          Set.of(
              "noc_operator",
              "noc_supervisor",
              "network_engineer",
              "service_manager",
              "nbi_client"))),
  TICKET_CLOSE(
      "ticket:close",
      Map.of(
          Scope.TENANT,
          Set.of("noc_supervisor"),
          Scope.OWN,
          Set.of("noc_operator", "network_engineer"))),
  CHANGE_REQUEST(
      "change:request", Map.of(Scope.TENANT, Set.of("noc_supervisor", "network_engineer"))),
  CHANGE_APPROVE(
      "change:approve", Map.of(Scope.FOUR_EYES, Set.of("noc_supervisor", "tenant_admin"))),
  WINDOW_CONTROL("window:control", Map.of(Scope.TENANT, Set.of("noc_supervisor"))),
  ONCALL_MANAGE("oncall:manage", Map.of(Scope.TENANT, Set.of("noc_supervisor", "tenant_admin"))),
  SEARCH_USE(
      "search:use",
      Map.of(
          Scope.TENANT,
          Set.of(
              "noc_operator",
              "noc_supervisor",
              "network_engineer",
              "service_manager",
              "tenant_admin",
              "auditor"))),
  AUDIT_READ(
      "audit:read",
      Map.of(
          Scope.PLATFORM,
          Set.of("platform_admin"),
          Scope.TENANT,
          Set.of("tenant_admin", "auditor"))),
  HUB_MANAGE("hub:manage", Map.of(Scope.TENANT, Set.of("tenant_admin", "nbi_client"))),
  DASHBOARD_USE(
      "dashboard:use",
      Map.of(
          Scope.OWN,
          Set.of(
              "noc_operator",
              "noc_supervisor",
              "network_engineer",
              "service_manager",
              "tenant_admin",
              "auditor"))),
  DASHBOARD_ADMIN("dashboard:admin", Map.of(Scope.TENANT, Set.of("tenant_admin"))),
  TENANT_MANAGE("tenant:manage", Map.of(Scope.PLATFORM, Set.of("platform_admin"))),
  TENANT_SETTING_MANAGE("tenant-setting:manage", Map.of(Scope.TENANT, Set.of("tenant_admin")));

  public enum Scope {
    PLATFORM,
    TENANT,
    FOUR_EYES,
    OWN
  }

  private final String code;
  private final Map<Scope, Set<String>> holders;

  Permission(String code, Map<Scope, Set<String>> holders) {
    this.code = code;
    this.holders = holders;
  }

  public String code() {
    return code;
  }

  public boolean isHeldBy(Collection<String> roles, Set<Scope> scopes) {
    return scopes.stream()
        .anyMatch(
            scope -> roles.stream().anyMatch(holders.getOrDefault(scope, Set.of())::contains));
  }

  public static List<String> codesOf(Collection<String> roles) {
    return Arrays.stream(values())
        .filter(permission -> permission.isHeldBy(roles, EnumSet.allOf(Scope.class)))
        .map(Permission::code)
        .toList();
  }
}
