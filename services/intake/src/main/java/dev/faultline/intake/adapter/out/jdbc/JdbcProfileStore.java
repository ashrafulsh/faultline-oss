package dev.faultline.intake.adapter.out.jdbc;

import dev.faultline.intake.application.Position;
import dev.faultline.intake.application.ProfileStore;
import dev.faultline.intake.domain.Binding.Generation;
import dev.faultline.intake.domain.CredentialProfile;
import dev.faultline.intake.domain.Login;
import dev.faultline.intake.domain.Passphrases;
import dev.faultline.intake.domain.Rotation;
import dev.faultline.platform.vault.FieldCipher;
import dev.faultline.platform.vault.FieldCipher.Place;
import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
@Transactional
class JdbcProfileStore implements ProfileStore {

  static final String TABLE = "credential_profile";
  static final String AUTH = "auth_secret_enc";
  static final String PRIVACY = "priv_secret_enc";
  static final String NEXT_AUTH = "next_auth_secret_enc";
  static final String NEXT_PRIVACY = "next_priv_secret_enc";

  private static final String PROFILE =
      """
      select p.id, p.name, p.user_name, p.auth_proto, p.priv_proto, p.key_extension, p.version,
             p.created_at, p.updated_at, p.next_user_name, p.next_until, r.sources, r.seen,
             exists (select from event_source s
                      where s.tenant_id = p.tenant_id
                        and (s.profile_id = p.id or s.poll_profile_id = p.id)) as in_use
        from credential_profile p
        cross join lateral (
          select count(*) as sources, count(b.seen_at) as seen
            from event_source s
            join source_binding b on b.tenant_id = s.tenant_id and b.source_id = s.id
           where p.next_user_name is not null
             and s.tenant_id = p.tenant_id and s.profile_id = p.id
             and b.generation = 'NEXT') r
      """;

  private final JdbcClient database;
  private final FieldCipher vault;

  JdbcProfileStore(JdbcClient database, FieldCipher vault) {
    this.database = database;
    this.vault = vault;
  }

  @Override
  public List<CredentialProfile> page(Position after, int most) {
    return database
        .sql(PROFILE + "where (p.name, p.id) > (?, ?) order by p.name, p.id limit ?")
        .params(after.name(), after.id(), most)
        .query(JdbcProfileStore::profile)
        .list();
  }

  @Override
  public Optional<CredentialProfile> find(UUID id) {
    return database
        .sql(PROFILE + "where p.id = ?")
        .param(id)
        .query(JdbcProfileStore::profile)
        .optional();
  }

  @Override
  public Optional<CredentialProfile> lock(UUID id) {
    database
        .sql("select id from credential_profile where id = ? for update")
        .param(id)
        .query(UUID.class)
        .optional();
    return find(id);
  }

  @Override
  public Optional<Used> use(UUID id) {
    return database
        .sql(
            """
            select name, user_name, auth_proto, priv_proto, key_extension, next_user_name
              from credential_profile where id = ? for share
            """)
        .param(id)
        .query((row, number) -> new Used(Rows.login(row), row.getString("next_user_name")))
        .optional();
  }

  @Override
  public void hold(Collection<UUID> ids) {
    if (!ids.isEmpty()) {
      database
          .sql("select id from credential_profile where id = any(?) order by id for share")
          .param(ids.toArray(UUID[]::new))
          .query(UUID.class)
          .list();
    }
  }

  @Override
  public void add(UUID tenant, CredentialProfile profile, Passphrases passphrases) {
    Login login = profile.login();
    Rows.unlessTaken(
        () ->
            database
                .sql(
                    """
                    insert into credential_profile
                      (id, tenant_id, name, user_name, auth_proto, priv_proto, key_extension,
                       auth_secret_enc, priv_secret_enc, version, created_at, updated_at)
                    values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """)
                .params(
                    profile.id(),
                    tenant,
                    login.name(),
                    login.userName(),
                    login.authProtocol().name(),
                    login.privacyProtocol().name(),
                    login.keyExtension().name(),
                    hidden(tenant, profile.id(), AUTH, passphrases.auth()),
                    hidden(tenant, profile.id(), PRIVACY, passphrases.privacy()),
                    profile.version(),
                    Timestamp.from(profile.createdAt()),
                    Timestamp.from(profile.updatedAt()))
                .update());
  }

  @Override
  public void replace(UUID tenant, CredentialProfile profile, Optional<Passphrases> passphrases) {
    Login login = profile.login();
    Rows.unlessTaken(
        () ->
            database
                .sql(
                    """
                    update credential_profile
                       set name = :name, user_name = :user, auth_proto = :auth,
                           priv_proto = :privacy, key_extension = :extension,
                           auth_secret_enc = coalesce(:auth_secret, auth_secret_enc),
                           priv_secret_enc = coalesce(:priv_secret, priv_secret_enc),
                           version = :version, updated_at = :now
                     where id = :id
                    """)
                .param("name", login.name())
                .param("user", login.userName())
                .param("auth", login.authProtocol().name())
                .param("privacy", login.privacyProtocol().name())
                .param("extension", login.keyExtension().name())
                .param(
                    "auth_secret",
                    passphrases
                        .map(given -> hidden(tenant, profile.id(), AUTH, given.auth()))
                        .orElse(null))
                .param(
                    "priv_secret",
                    passphrases
                        .map(given -> hidden(tenant, profile.id(), PRIVACY, given.privacy()))
                        .orElse(null))
                .param("version", profile.version())
                .param("now", Timestamp.from(profile.updatedAt()))
                .param("id", profile.id())
                .update());
  }

  @Override
  public void startRotation(
      UUID tenant, CredentialProfile profile, Passphrases passphrases, Instant until) {
    database
        .sql(
            """
            update credential_profile
               set next_user_name = ?, next_auth_secret_enc = ?, next_priv_secret_enc = ?,
                   next_until = ?, version = ?, updated_at = ?
             where id = ?
            """)
        .params(
            profile.login().userName(),
            hidden(tenant, profile.id(), NEXT_AUTH, passphrases.auth()),
            hidden(tenant, profile.id(), NEXT_PRIVACY, passphrases.privacy()),
            Timestamp.from(until),
            profile.version(),
            Timestamp.from(profile.updatedAt()),
            profile.id())
        .update();
  }

  @Override
  public void endRotation(UUID tenant, CredentialProfile profile, Generation kept) {
    Optional<Passphrases> next =
        kept == Generation.NEXT ? Optional.of(next(tenant, profile.id())) : Optional.empty();
    database
        .sql(
            """
            update credential_profile
               set next_user_name = null, next_auth_secret_enc = null, next_priv_secret_enc = null,
                   next_until = null
             where id = ?
            """)
        .param(profile.id())
        .update();
    replace(tenant, profile, next);
  }

  private Passphrases next(UUID tenant, UUID profile) {
    return database
        .sql(
            """
            select next_auth_secret_enc, next_priv_secret_enc from credential_profile where id = ?
            """)
        .param(profile)
        .query(
            (row, number) ->
                new Passphrases(
                    shown(row, tenant, profile, NEXT_AUTH),
                    shown(row, tenant, profile, NEXT_PRIVACY)))
        .single();
  }

  private String shown(ResultSet row, UUID tenant, UUID profile, String column)
      throws SQLException {
    return new String(
        vault.decrypt(row.getString(column), new Place(tenant, TABLE, column, profile)),
        StandardCharsets.UTF_8);
  }

  @Override
  public void forgetKeys(UUID id) {
    database.sql("delete from engine_key where profile_id = ?").param(id).update();
  }

  @Override
  public void remove(UUID id) {
    database.sql("delete from credential_profile where id = ?").param(id).update();
  }

  private String hidden(UUID tenant, UUID row, String column, String secret) {
    return vault.encrypt(
        secret.getBytes(StandardCharsets.UTF_8), new Place(tenant, TABLE, column, row));
  }

  private static CredentialProfile profile(ResultSet row, int number) throws SQLException {
    return new CredentialProfile(
        row.getObject("id", UUID.class),
        Rows.login(row),
        row.getString("next_user_name") == null
            ? null
            : new Rotation(
                row.getString("next_user_name"),
                Rows.moment(row, "next_until"),
                row.getInt("sources"),
                row.getInt("seen")),
        row.getBoolean("in_use"),
        row.getInt("version"),
        Rows.moment(row, "created_at"),
        Rows.moment(row, "updated_at"));
  }
}
