package dev.faultline.intake.adapter.out.jdbc;

import dev.faultline.intake.application.AuthorityStore;
import dev.faultline.intake.domain.Certificates;
import dev.faultline.intake.domain.TenantAuthority;
import dev.faultline.intake.domain.TenantAuthority.State;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
@Transactional
class JdbcAuthorityStore implements AuthorityStore {

  private static final String AUTHORITY =
      """
      select c.id, c.name, c.pem, c.challenge, c.state, c.version, c.created_at, c.updated_at,
             (select count(*) from event_source s
               where s.tenant_id = c.tenant_id and s.authority_id = c.id) as sources
        from tenant_ca c where c.state <> 'DELETED'
      """;

  private final JdbcClient database;

  JdbcAuthorityStore(JdbcClient database) {
    this.database = database;
  }

  @Override
  public List<TenantAuthority> all() {
    return database
        .sql(AUTHORITY + "order by c.name limit 5")
        .query(JdbcAuthorityStore::authority)
        .list();
  }

  @Override
  public Optional<TenantAuthority> lock(UUID id) {
    return held(id, "update");
  }

  @Override
  public Optional<TenantAuthority> use(UUID id) {
    return held(id, "share");
  }

  private Optional<TenantAuthority> held(UUID id, String strength) {
    database
        .sql("select id from tenant_ca where id = ? for " + strength)
        .param(id)
        .query(UUID.class)
        .optional();
    return database
        .sql(AUTHORITY + "and c.id = ?")
        .param(id)
        .query(JdbcAuthorityStore::authority)
        .optional();
  }

  @Override
  public void add(UUID tenant, TenantAuthority authority) {
    Rows.unlessTaken(
        () ->
            database
                .sql(
                    """
                    insert into tenant_ca
                      (id, tenant_id, name, pem, fingerprint, key_hash, challenge, state, not_after,
                       version, created_at, updated_at)
                    values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """)
                .params(
                    authority.id(),
                    tenant,
                    authority.name(),
                    Certificates.pem(authority.certificate()),
                    HexFormat.of().parseHex(authority.fingerprint()),
                    Certificates.keyHash(authority.certificate()),
                    authority.challenge(),
                    authority.state().name(),
                    Timestamp.from(authority.notAfter()),
                    authority.version(),
                    Timestamp.from(authority.createdAt()),
                    Timestamp.from(authority.updatedAt()))
                .update());
  }

  @Override
  public void prove(TenantAuthority proven) {
    Rows.unlessTaken(() -> store(proven));
  }

  @Override
  public void remove(TenantAuthority removed) {
    int gone =
        database
            .sql(
                """
                delete from tenant_ca c
                 where c.id = ?
                   and not exists (select from event_source s
                                    where s.tenant_id = c.tenant_id and s.authority_id = c.id)
                """)
            .param(removed.id())
            .update();
    if (gone == 0) {
      store(removed);
    }
  }

  private void store(TenantAuthority authority) {
    database
        .sql("update tenant_ca set state = ?, version = ?, updated_at = ? where id = ?")
        .params(
            authority.state().name(),
            authority.version(),
            Timestamp.from(authority.updatedAt()),
            authority.id())
        .update();
  }

  private static TenantAuthority authority(ResultSet row, int number) throws SQLException {
    return new TenantAuthority(
        row.getObject("id", UUID.class),
        row.getString("name"),
        Certificates.read(row.getString("pem")),
        row.getString("challenge"),
        State.valueOf(row.getString("state")),
        row.getInt("sources"),
        row.getInt("version"),
        Rows.moment(row, "created_at"),
        Rows.moment(row, "updated_at"));
  }
}
