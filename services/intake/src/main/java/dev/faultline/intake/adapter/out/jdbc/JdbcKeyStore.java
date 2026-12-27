package dev.faultline.intake.adapter.out.jdbc;

import dev.faultline.intake.application.KeyStore;
import dev.faultline.platform.vault.FieldCipher;
import dev.faultline.platform.vault.FieldCipher.Place;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.IntFunction;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
@Transactional
class JdbcKeyStore implements KeyStore {

  static final String TABLE = "engine_key";
  static final String AUTH = "auth_key_enc";
  static final String PRIVACY = "priv_key_enc";

  private final JdbcClient database;
  private final FieldCipher vault;

  JdbcKeyStore(JdbcClient database, FieldCipher vault) {
    this.database = database;
    this.vault = vault;
  }

  private record Row(UUID id, Made made, String auth, String privacy) {}

  @Override
  public void keep(UUID tenant, Collection<Made> made) {
    List<Row> rows = made.stream().map(one -> row(tenant, one)).toList();
    database
        .sql(
            """
            insert into engine_key
              (id, tenant_id, binding_id, profile_id, engine_id, auth_key_enc, priv_key_enc)
            select n.id, p.tenant_id, b.id, p.id, decode(n.engine, 'hex'), n.auth, n.privacy
              from unnest(?::uuid[], ?::uuid[], ?::uuid[], ?::int[], ?::text[], ?::text[], ?::text[])
                     as n (id, binding, profile, version, engine, auth, privacy)
              join credential_profile p on p.id = n.profile and p.version = n.version
              join source_binding b on b.id = n.binding
               for share of p
            on conflict (tenant_id, binding_id) do update
               set id = excluded.id, profile_id = excluded.profile_id,
                   engine_id = excluded.engine_id, auth_key_enc = excluded.auth_key_enc,
                   priv_key_enc = excluded.priv_key_enc
            """)
        .param(column(rows, UUID[]::new, Row::id))
        .param(column(rows, UUID[]::new, row -> row.made().binding()))
        .param(column(rows, UUID[]::new, row -> row.made().profile()))
        .param(column(rows, Integer[]::new, row -> row.made().profileVersion()))
        .param(column(rows, String[]::new, row -> row.made().engine().hex()))
        .param(column(rows, String[]::new, Row::auth))
        .param(column(rows, String[]::new, Row::privacy))
        .update();
  }

  private Row row(UUID tenant, Made made) {
    UUID id = UUID.randomUUID();
    return new Row(
        id,
        made,
        vault.encrypt(made.keys().auth(), new Place(tenant, TABLE, AUTH, id)),
        vault.encrypt(made.keys().privacy(), new Place(tenant, TABLE, PRIVACY, id)));
  }

  private static <T> T[] column(List<Row> rows, IntFunction<T[]> array, Function<Row, T> value) {
    return rows.stream().map(value).toArray(array);
  }
}
