package dev.faultline.platform.vault;

import dev.faultline.platform.tenancy.TenantContext;
import dev.faultline.platform.tenancy.TenantDirectory;
import dev.faultline.platform.vault.FieldCipher.Place;
import dev.faultline.platform.vault.VaultColumns.Column;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionOperations;

final class Rewrap {

  private record Row(UUID id, String hidden) {}

  private static final Logger LOG = LoggerFactory.getLogger(Rewrap.class);
  private static final int CHUNK = 100;
  private static final UUID BEFORE_ALL = new UUID(0, 0);

  private final JdbcClient database;
  private final TransactionOperations transaction;
  private final TenantDirectory tenants;
  private final FieldCipher cipher;
  private final List<Column> columns;

  Rewrap(
      JdbcClient database,
      TransactionOperations transaction,
      TenantDirectory tenants,
      FieldCipher cipher,
      VaultColumns columns) {
    this.database = database;
    this.transaction = transaction;
    this.tenants = tenants;
    this.cipher = cipher;
    this.columns = columns.columns();
  }

  void requireKeys() {
    tenants
        .all()
        .forEach(
            tenant ->
                TenantContext.run(
                    tenant,
                    () -> columns.forEach(column -> numbers(column).forEach(cipher::requireKey))));
  }

  private List<Integer> numbers(Column column) {
    return transaction.execute(
        begun ->
            database
                .sql(
                    "select distinct substring(%1$s from '^v([0-9]{1,9}):')::int from %2$s where %1$s ~ '^v[0-9]{1,9}:' order by 1 limit 100"
                        .formatted(column.name(), column.table()))
                .query(Integer.class)
                .list());
  }

  void all() {
    tenants
        .all()
        .forEach(
            tenant -> {
              try {
                TenantContext.run(tenant, () -> columns.forEach(column -> all(tenant, column)));
              } catch (DataAccessException | TransactionException notNow) {
                LOG.warn(
                    "old keys of {} stay in use for another hour: {}", tenant, notNow.toString());
              }
            });
  }

  private void all(UUID tenant, Column column) {
    UUID last = BEFORE_ALL;
    while (last != null) {
      UUID after = last;
      last = transaction.execute(begun -> chunk(tenant, column, after));
    }
  }

  private UUID chunk(UUID tenant, Column column, UUID after) {
    List<Row> rows =
        database
            .sql(
                "select id, %1$s as hidden from %2$s where id > ? and %1$s not like ? order by id limit ? for update"
                    .formatted(column.name(), column.table()))
            .params(after, cipher.newestPrefix() + "%", CHUNK)
            .query(Row.class)
            .list();
    List<UUID> ids = new ArrayList<>(rows.size());
    List<String> moved = new ArrayList<>(rows.size());
    for (Row row : rows) {
      Place place = new Place(tenant, column.table(), column.name(), row.id());
      try {
        moved.add(cipher.encrypt(cipher.decrypt(row.hidden(), place), place));
        ids.add(row.id());
      } catch (IllegalStateException unreadable) {
        LOG.error("a value keeps its old key: {}", unreadable.getMessage());
      }
    }
    if (!ids.isEmpty()) {
      database
          .sql(
              "update %2$s set %1$s = moved.hidden from unnest(?::uuid[], ?::text[]) as moved (id, hidden) where %2$s.id = moved.id"
                  .formatted(column.name(), column.table()))
          .params(ids.toArray(UUID[]::new), moved.toArray(String[]::new))
          .update();
    }
    return rows.size() < CHUNK ? null : rows.getLast().id();
  }
}
