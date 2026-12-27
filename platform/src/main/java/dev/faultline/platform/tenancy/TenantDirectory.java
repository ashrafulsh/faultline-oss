package dev.faultline.platform.tenancy;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;

public final class TenantDirectory {

  private static final Logger LOG = LoggerFactory.getLogger(TenantDirectory.class);

  private final JdbcClient database;

  TenantDirectory(JdbcClient database) {
    this.database = database;
  }

  public Optional<Tenant> find(UUID id) {
    return database
        .sql("select tenant_id as id, slug, name, zone, status from tenant_ref where tenant_id = ?")
        .param(id)
        .query(Tenant.class)
        .optional();
  }

  public Set<UUID> known(Collection<UUID> ids) {
    return database
        .sql("select tenant_id from tenant_ref where tenant_id = any(?)")
        .param(ids.toArray(UUID[]::new))
        .query(UUID.class)
        .set();
  }

  public boolean isOn(UUID tenant, String setting) {
    return database
        .sql("select coalesce((settings ->> ?)::boolean, ?) from tenant_ref where tenant_id = ?")
        .params(setting, SettingRules.standardOf(setting), tenant)
        .query(Boolean.class)
        .single();
  }

  public Set<UUID> having(String setting) {
    return database
        .sql("select tenant_id from tenant_ref where coalesce((settings ->> ?)::boolean, ?)")
        .params(setting, SettingRules.standardOf(setting))
        .query(UUID.class)
        .set();
  }

  public List<UUID> all() {
    return database.sql("select tenant_id from tenant_ref").query(UUID.class).list();
  }

  public void learn(Tenant tenant, String settings, int version) {
    int changed =
        database
            .sql(
                """
            insert into tenant_ref as known (tenant_id, slug, name, zone, status, settings, version)
            values (?, ?, ?, ?, ?, ?::jsonb, ?)
            on conflict (tenant_id) do update
               set slug = excluded.slug, name = excluded.name, zone = excluded.zone,
                   status = excluded.status, settings = excluded.settings, version = excluded.version
             where known.version < excluded.version
            """)
            .params(
                tenant.id(),
                tenant.slug(),
                tenant.name(),
                tenant.zone(),
                tenant.status().name(),
                settings,
                version)
            .update();
    if (changed == 0 && isBehind(tenant.id(), version)) {
      LOG.warn("a newer state of operator {} than version {} is kept", tenant.id(), version);
    }
  }

  private boolean isBehind(UUID tenant, int version) {
    return database
        .sql("select version > ? from tenant_ref where tenant_id = ?")
        .params(version, tenant)
        .query(Boolean.class)
        .single();
  }

  void keep(List<Tenant> tenants) {
    database
        .sql(
            """
            insert into tenant_ref (tenant_id, slug, name, zone, status, version)
            select *, 0 from unnest(?::uuid[], ?::text[], ?::text[], ?::text[], ?::text[])
            on conflict (tenant_id) do nothing
            """)
        .param(tenants.stream().map(Tenant::id).toArray(UUID[]::new))
        .param(column(tenants, Tenant::slug))
        .param(column(tenants, Tenant::name))
        .param(column(tenants, Tenant::zone))
        .param(column(tenants, tenant -> tenant.status().name()))
        .update();
  }

  private static String[] column(List<Tenant> tenants, Function<Tenant, String> value) {
    return tenants.stream().map(value).toArray(String[]::new);
  }
}
