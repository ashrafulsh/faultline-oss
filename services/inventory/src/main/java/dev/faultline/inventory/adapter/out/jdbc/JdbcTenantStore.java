package dev.faultline.inventory.adapter.out.jdbc;

import dev.faultline.inventory.application.TenantStore;
import dev.faultline.inventory.domain.Tenant;
import dev.faultline.inventory.domain.Tenant.Status;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

@Repository
@Transactional
class JdbcTenantStore implements TenantStore {

  private static final TypeReference<Map<String, Object>> SETTINGS = new TypeReference<>() {};

  private final JdbcClient database;
  private final JsonMapper json;

  JdbcTenantStore(JdbcClient database, JsonMapper json) {
    this.database = database;
    this.json = json;
  }

  @Override
  public boolean add(Tenant tenant) {
    Timestamp created = Timestamp.from(tenant.createdAt());
    return database
            .sql(
                """
                insert into tenant (id, slug, name, zone, status, settings, version, created_at, updated_at)
                values (?, ?, ?, ?, ?, ?::jsonb, ?, ?, ?)
                on conflict do nothing
                """)
            .params(
                tenant.id(),
                tenant.slug(),
                tenant.name(),
                tenant.zone(),
                tenant.status().name(),
                json.writeValueAsString(tenant.settings()),
                tenant.version(),
                created,
                created)
            .update()
        == 1;
  }

  @Override
  public Optional<Tenant> find(UUID id) {
    return database
        .sql(
            """
            select id, slug, name, zone, status, settings, version, created_at
              from tenant where id = ?
            """)
        .param(id)
        .query(this::tenant)
        .optional();
  }

  @Override
  public List<Tenant> after(String slug, int most) {
    return database
        .sql(
            """
            select id, slug, name, zone, status, settings, version, created_at
              from tenant where slug > ? order by slug limit ?
            """)
        .params(slug, most)
        .query(this::tenant)
        .list();
  }

  @Override
  public Optional<Tenant> changeStatus(UUID id, int version, Status status, Instant now) {
    return database
        .sql(
            """
            update tenant set status = ?, version = version + 1, updated_at = ?
             where id = ? and version = ?
            returning id, slug, name, zone, status, settings, version, created_at
            """)
        .params(status.name(), Timestamp.from(now), id, version)
        .query(this::tenant)
        .optional();
  }

  @Override
  public Optional<Tenant> changeSettings(
      UUID id, int version, Map<String, Object> settings, Instant now) {
    return database
        .sql(
            """
            update tenant set settings = ?::jsonb, version = version + 1, updated_at = ?
             where id = ? and version = ?
            returning id, slug, name, zone, status, settings, version, created_at
            """)
        .params(json.writeValueAsString(settings), Timestamp.from(now), id, version)
        .query(this::tenant)
        .optional();
  }

  private Tenant tenant(ResultSet row, int number) throws SQLException {
    return new Tenant(
        row.getObject("id", UUID.class),
        row.getString("slug"),
        row.getString("name"),
        row.getString("zone"),
        Status.valueOf(row.getString("status")),
        json.readValue(row.getString("settings"), SETTINGS),
        row.getInt("version"),
        row.getObject("created_at", OffsetDateTime.class).toInstant());
  }
}
