package dev.faultline.platform.tenancy;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import org.springframework.jdbc.core.simple.JdbcClient;

public final class TenantDirectory {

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

  public List<UUID> all() {
    return database.sql("select tenant_id from tenant_ref").query(UUID.class).list();
  }

  void keep(List<Tenant> tenants) {
    database
        .sql(
            """
            insert into tenant_ref (tenant_id, slug, name, zone, status)
            select * from unnest(?::uuid[], ?::text[], ?::text[], ?::text[], ?::text[])
            on conflict (tenant_id) do update
              set slug = excluded.slug, name = excluded.name, zone = excluded.zone, status = excluded.status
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
