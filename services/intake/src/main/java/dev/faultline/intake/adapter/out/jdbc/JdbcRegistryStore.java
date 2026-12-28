package dev.faultline.intake.adapter.out.jdbc;

import dev.faultline.intake.application.RegistryStore;
import dev.faultline.intake.domain.AddressRange;
import dev.faultline.intake.domain.Anchors.Anchor;
import dev.faultline.intake.domain.Binding.Generation;
import dev.faultline.intake.domain.Binding.Scheme;
import dev.faultline.intake.domain.Certificates;
import dev.faultline.intake.domain.EngineClock;
import dev.faultline.intake.domain.EngineId;
import dev.faultline.intake.domain.LocalKeys;
import dev.faultline.intake.domain.Passphrases;
import dev.faultline.intake.domain.Sender;
import dev.faultline.intake.domain.SourceChannel;
import dev.faultline.intake.domain.SyslogSource;
import dev.faultline.intake.domain.VesLogin;
import dev.faultline.platform.vault.FieldCipher;
import dev.faultline.platform.vault.FieldCipher.Place;
import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Collectors;
import javax.sql.DataSource;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Repository
@Transactional(
    transactionManager = "registryTransactions",
    readOnly = true,
    isolation = Isolation.REPEATABLE_READ)
class JdbcRegistryStore implements RegistryStore {

  private static final Logger LOG = LoggerFactory.getLogger(JdbcRegistryStore.class);
  private static final int MOST = 50_000;

  private final JdbcClient database;
  private final FieldCipher vault;

  JdbcRegistryStore(@Qualifier("registryDatabase") DataSource database, FieldCipher vault) {
    this.database = JdbcClient.create(database);
    this.vault = vault;
  }

  private record Named(
      Scheme scheme,
      String binding,
      Sender sender,
      @Nullable ZoneId zone,
      @Nullable String secretHash) {

    boolean isBoundToAnAddress() {
      return scheme == Scheme.V2C || scheme == Scheme.SYSLOG_HOST;
    }

    SyslogSource source() {
      return new SyslogSource(sender, zone);
    }

    boolean isIn(Map<UUID, List<AddressRange>> ranges) {
      String address = binding.substring(binding.lastIndexOf('@') + 1);
      return ranges.getOrDefault(sender.tenant(), List.of()).stream()
          .anyMatch(range -> range.contains(address));
    }
  }

  private record Range(UUID tenant, AddressRange range) {}

  @Override
  public Found load(EngineId own) {
    Map<UUID, List<AddressRange>> ranges = ranges();
    List<Named> named =
        named().stream().filter(one -> !one.isBoundToAnAddress() || one.isIn(ranges)).toList();
    return new Found(
        engines(own),
        named.stream()
            .filter(one -> one.scheme() == Scheme.V2C)
            .collect(Collectors.toMap(Named::binding, Named::sender)),
        lines(named, Scheme.SYSLOG_HOST),
        lines(named, Scheme.TLS_CN),
        named.stream()
            .filter(one -> one.scheme() == Scheme.VES_USER)
            .collect(
                Collectors.toMap(
                    Named::binding, one -> new VesLogin(one.sender(), one.secretHash()))),
        authorities(),
        ranges);
  }

  private static Map<String, SyslogSource> lines(List<Named> named, Scheme scheme) {
    return named.stream()
        .filter(one -> one.scheme() == scheme && one.zone() != null)
        .collect(Collectors.toMap(Named::binding, Named::source));
  }

  private List<Anchor> authorities() {
    return whole(
            "certificate authorities",
            database
                .sql("select id, tenant_id, pem from tenant_ca where state = 'VERIFIED' limit ?")
                .param(MOST)
                .query((row, number) -> anchor(row))
                .list())
        .stream()
        .filter(Objects::nonNull)
        .toList();
  }

  private static @Nullable Anchor anchor(ResultSet row) throws SQLException {
    try {
      return new Anchor(
          row.getObject("tenant_id", UUID.class), Certificates.read(row.getString("pem")));
    } catch (IllegalArgumentException unreadable) {
      LOG.error(
          "authority {} is left out: {}", row.getObject("id", UUID.class), unreadable.getMessage());
      return null;
    }
  }

  @Override
  public List<Ending> ending(Instant before) {
    return whole(
        "authorities that end soon",
        database
            .sql(
                """
                select tenant_id, name, not_after from tenant_ca
                 where state = 'VERIFIED' and not_after < ? order by not_after limit ?
                """)
            .params(Timestamp.from(before), MOST)
            .query(
                (row, number) ->
                    new Ending(
                        row.getObject("tenant_id", UUID.class),
                        row.getString("name"),
                        Rows.moment(row, "not_after")))
            .list());
  }

  @Override
  public List<Overdue> overdue(Instant now) {
    return whole(
        "logins that change for too long",
        database
            .sql(
                """
                select p.tenant_id, p.id, count(s.id) as sources,
                       coalesce((array_agg(s.name order by s.name)
                                   filter (where s.id is not null))[1:20], '{}') as names
                  from credential_profile p
                  left join (event_source s
                             join source_binding b
                               on b.tenant_id = s.tenant_id and b.source_id = s.id
                              and b.generation = 'NEXT' and b.seen_at is null)
                    on s.tenant_id = p.tenant_id and s.profile_id = p.id
                 where p.next_until < ?
                 group by p.tenant_id, p.id
                 limit ?
                """)
            .params(Timestamp.from(now), MOST)
            .query(
                (row, number) ->
                    new Overdue(
                        row.getObject("tenant_id", UUID.class),
                        row.getObject("id", UUID.class),
                        row.getInt("sources"),
                        List.of((String[]) row.getArray("names").getArray())))
            .list());
  }

  private List<Engine> engines(EngineId own) {
    return whole(
            "engines",
            database
                .sql(
                    """
                    select s.tenant_id, s.id as source_id, s.element_id, s.channel,
                           b.id as binding_id, b.generation, e.engine_id,
                           coalesce(o.created_at, s.created_at) as created_at,
                           t.boots, t.engine_time, t.latest_received, t.seen_at,
                           p.id as profile_id, p.version, p.name, e.user_name, p.auth_proto,
                           p.priv_proto, p.key_extension,
                           k.id as key_id, k.auth_key_enc, k.priv_key_enc,
                           case when k.id is null then p.auth_secret_enc end as auth_secret_enc,
                           case when k.id is null then p.priv_secret_enc end as priv_secret_enc,
                           case when k.id is null then p.next_auth_secret_enc end
                             as next_auth_secret_enc,
                           case when k.id is null then p.next_priv_secret_enc end
                             as next_priv_secret_enc
                      from event_source s
                      join credential_profile p on p.tenant_id = s.tenant_id and p.id = s.profile_id
                      join source_binding b
                        on b.tenant_id = s.tenant_id and b.source_id = s.id
                       and b.scheme in ('ENGINE_USER', 'INFORM_USER')
                      left join engine_owner o
                        on o.tenant_id = s.tenant_id and o.source_id = s.id and o.engine_id <> :own
                      cross join lateral (
                        select case b.scheme when 'INFORM_USER' then :own else o.engine_id end
                                 as engine_id,
                               case when b.scheme = 'INFORM_USER' then b.value
                                    when b.generation = 'NEXT' then p.next_user_name
                                    else p.user_name end
                                 as user_name) e
                      left join engine_time t
                        on t.tenant_id = s.tenant_id and t.engine_id = o.engine_id
                      left join engine_key k
                        on k.tenant_id = b.tenant_id and k.binding_id = b.id
                       and k.profile_id = p.id and k.engine_id = e.engine_id
                     where s.enabled and e.engine_id is not null
                     limit :most
                    """)
                .param("own", own.bytes())
                .param("most", MOST)
                .query((row, number) -> engine(row))
                .list())
        .stream()
        .filter(Objects::nonNull)
        .toList();
  }

  private List<Named> named() {
    return whole(
        "communities, syslog hosts, common names and VES users",
        database
            .sql(
                """
                select b.scheme, b.value, b.id as binding_id, s.tenant_id, s.id as source_id,
                       s.element_id, s.syslog_zone, encode(b.secret_hash, 'hex') as secret_hash
                  from source_binding b
                  join event_source s on s.tenant_id = b.tenant_id and s.id = b.source_id
                  left join tenant_ca a on a.tenant_id = s.tenant_id and a.id = s.authority_id
                 where s.enabled
                   and (b.scheme in ('V2C', 'SYSLOG_HOST')
                        or b.scheme = 'TLS_CN' and a.state = 'VERIFIED'
                        or b.scheme = 'VES_USER' and b.secret_hash is not null)
                 limit ?
                """)
            .param(MOST)
            .query(
                (row, number) ->
                    new Named(
                        Scheme.valueOf(row.getString("scheme")),
                        row.getString("value"),
                        sender(row),
                        zone(row),
                        row.getString("secret_hash")))
            .list());
  }

  private Map<UUID, List<AddressRange>> ranges() {
    return whole(
            "address ranges",
            database
                .sql(
                    """
                    select tenant_id, host(cidr) || '/' || masklen(cidr) as range
                      from tenant_source_range limit ?
                    """)
                .param(MOST)
                .query(
                    (row, number) ->
                        new Range(
                            row.getObject("tenant_id", UUID.class),
                            AddressRange.of(row.getString("range")).orElseThrow()))
                .list())
        .stream()
        .collect(
            Collectors.groupingBy(
                Range::tenant, Collectors.mapping(Range::range, Collectors.toList())));
  }

  private static <T> List<T> whole(String what, List<T> rows) {
    if (rows.size() == MOST) {
      LOG.error("only the first {} {} are in use", MOST, what);
    }
    return rows;
  }

  private @Nullable Engine engine(ResultSet row) throws SQLException {
    UUID tenant = row.getObject("tenant_id", UUID.class);
    UUID profile = row.getObject("profile_id", UUID.class);
    UUID key = row.getObject("key_id", UUID.class);
    boolean isNext = Generation.NEXT.name().equals(row.getString("generation"));
    try {
      return new Engine(
          sender(row),
          SourceChannel.valueOf(row.getString("channel")),
          EngineId.of(row.getBytes("engine_id")),
          Rows.moment(row, "created_at"),
          clock(row),
          profile,
          row.getInt("version"),
          Rows.login(row),
          key == null
              ? null
              : new LocalKeys(
                  shown(row, tenant, JdbcKeyStore.TABLE, JdbcKeyStore.AUTH, key),
                  shown(row, tenant, JdbcKeyStore.TABLE, JdbcKeyStore.PRIVACY, key)),
          key != null
              ? null
              : new Passphrases(
                  passphrase(
                      row,
                      tenant,
                      isNext ? JdbcProfileStore.NEXT_AUTH : JdbcProfileStore.AUTH,
                      profile),
                  passphrase(
                      row,
                      tenant,
                      isNext ? JdbcProfileStore.NEXT_PRIVACY : JdbcProfileStore.PRIVACY,
                      profile)));
    } catch (IllegalStateException unreadable) {
      LOG.error(
          "source {} is left out: {}",
          row.getObject("source_id", UUID.class),
          unreadable.getMessage());
      return null;
    }
  }

  private byte[] shown(ResultSet row, UUID tenant, String table, String column, UUID id)
      throws SQLException {
    return vault.decrypt(row.getString(column), new Place(tenant, table, column, id));
  }

  private String passphrase(ResultSet row, UUID tenant, String column, UUID profile)
      throws SQLException {
    return new String(
        shown(row, tenant, JdbcProfileStore.TABLE, column, profile), StandardCharsets.UTF_8);
  }

  private static @Nullable ZoneId zone(ResultSet row) throws SQLException {
    String zone = row.getString("syslog_zone");
    try {
      return zone == null ? null : ZoneId.of(zone);
    } catch (DateTimeException unknown) {
      LOG.error(
          "source {} is left out: {}",
          row.getObject("source_id", UUID.class),
          unknown.getMessage());
      return null;
    }
  }

  private static Sender sender(ResultSet row) throws SQLException {
    return new Sender(
        row.getObject("tenant_id", UUID.class),
        row.getObject("source_id", UUID.class),
        row.getObject("element_id", UUID.class),
        row.getObject("binding_id", UUID.class));
  }

  private static @Nullable EngineClock clock(ResultSet row) throws SQLException {
    return row.getObject("boots") == null
        ? null
        : new EngineClock(
            row.getInt("boots"),
            row.getInt("engine_time"),
            row.getInt("latest_received"),
            Rows.moment(row, "seen_at"));
  }
}
