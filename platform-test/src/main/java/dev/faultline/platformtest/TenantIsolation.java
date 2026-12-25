package dev.faultline.platformtest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import java.sql.SQLException;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.stream.Stream;
import org.assertj.core.api.InstanceOfAssertFactories;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionOperations;

@SpringBootTest
public abstract class TenantIsolation {

  protected static final UUID VELDMARK = UUID.fromString("11111111-1111-7111-8111-111111111111");
  protected static final UUID OSTREL = UUID.fromString("22222222-2222-7222-8222-222222222222");

  private static final String POLICY =
      "(tenant_id = (NULLIF(current_setting('app.tenant_id'::text, true), ''::text))::uuid)";
  private static final String NOT_ALLOWED = "42501";

  private static final String SENT =
      """
      insert into outbox_event
        (id, broker, tenant_id, topic, msg_key, type, payload, payload_bytes, headers, created_at, published_at)
      values (?, 'KAFKA', ?, 'a', 'b', 'c', '{}', 2, '{}', now(), now())
      """;
  private static final String SEEN =
      "insert into inbox_message (consumer, message_id, tenant_id, processed_at) values ('a', ?, ?, now())";

  private static final String NOTED =
      """
      insert into audit_event (id, tenant_id, at, action, object_type, object_id)
      values (?, ?, now(), 'a', 'b', 'c')
      """;

  private static final String ANSWERED =
      """
      insert into idempotency_key (tenant_id, actor, key, request_hash, status, headers, body, created_at)
      values (?, 'a', 'b', '', 201, '{}', '', now()) on conflict do nothing
      """;

  @Autowired private JdbcClient database;
  @Autowired private TransactionOperations transactions;

  protected abstract void writeOneRowIntoEachTable(UUID tenant);

  protected final void writeSharedRows(UUID tenant) {
    database.sql(NOTED).params(UUID.randomUUID(), tenant).update();
    database.sql(SENT).params(UUID.randomUUID(), tenant).update();
    database.sql(SEEN).params(UUID.randomUUID(), tenant).update();
    database.sql(ANSWERED).param(tenant).update();
  }

  @Test
  void rulesSeeTheTablesOfThisService() {
    assertThat(tables()).isNotEmpty();
  }

  @TestFactory
  Stream<DynamicTest> f02T08_tableShowsOnlyTheRowsOfItsTenant() {
    writeOneRowIntoEachTable(VELDMARK);
    writeOneRowIntoEachTable(OSTREL);
    awaitSealed(VELDMARK);
    awaitSealed(OSTREL);
    return tables().stream()
        .map(table -> DynamicTest.dynamicTest(table, () -> assertIsolated(table)));
  }

  @Test
  void f02T08_loginOfTheServiceCannotPassByThePolicies() {
    assertThat(
            names(
                """
                select rolname from pg_roles
                 where rolname = current_user and (rolsuper or rolbypassrls or rolcreaterole)
                union all
                select relname from pg_class where pg_get_userbyid(relowner) = current_user
                union all
                select relname from pg_class
                 where relispartition and relkind in ('r', 'p')
                   and (has_table_privilege(oid, 'delete, truncate')
                        or has_any_column_privilege(oid, 'select, insert, update'))
                union all
                select proname from pg_proc
                 where prosecdef and pronamespace::regnamespace::text !~ '^(pg_|information_schema)'
                   and has_function_privilege(oid, 'execute')
                """))
        .isEmpty();
  }

  private void awaitSealed(UUID tenant) {
    await().until(() -> !tenantsSeenBy(tenant, "audit_seal").isEmpty());
  }

  private void assertIsolated(String table) {
    assertThat(policiesForTheService(table)).containsExactly(POLICY + " | " + POLICY);
    assertThat(tenantsSeenBy(null, table)).as("without a tenant").isEmpty();
    assertThat(tenantsSeenBy(VELDMARK, table)).containsExactly(VELDMARK);
    assertThat(tenantsSeenBy(OSTREL, table)).containsExactly(OSTREL);
    assertThatThrownBy(() -> copyARowToAnotherTenant(table))
        .rootCause()
        .asInstanceOf(InstanceOfAssertFactories.type(SQLException.class))
        .extracting(SQLException::getSQLState)
        .isEqualTo(NOT_ALLOWED);
  }

  private List<String> tables() {
    return names(
        """
        select c.oid::regclass::text
          from pg_class c
          join pg_namespace n on n.oid = c.relnamespace
         where c.relkind in ('r', 'p')
           and not c.relispartition
           and n.nspname not in ('pg_catalog', 'information_schema')
           and c.relname <> 'tenant_ref'
           and exists (select from pg_attribute a
                        where a.attrelid = c.oid and a.attname = 'tenant_id' and not a.attisdropped)
         order by 1
        """);
  }

  private List<String> policiesForTheService(String table) {
    return database
        .sql(
            """
            select pg_get_expr(polqual, polrelid) || ' | ' || pg_get_expr(polwithcheck, polrelid)
              from pg_policy
             where polrelid = ?::regclass
               and polpermissive
               and (polroles = '{0}' or (select oid from pg_roles where rolname = current_user) = any(polroles))
            """)
        .param(table)
        .query(String.class)
        .list();
  }

  private List<UUID> tenantsSeenBy(UUID tenant, String table) {
    return as(
        tenant,
        () -> database.sql("select distinct tenant_id from " + table).query(UUID.class).list());
  }

  private void copyARowToAnotherTenant(String table) {
    as(
        VELDMARK,
        () ->
            database
                .sql(
                    """
                    insert into %1$s overriding system value
                    select (jsonb_populate_record(null::%1$s,
                              to_jsonb(own) || jsonb_build_object('tenant_id', ?::text))).*
                      from (select * from %1$s limit 1) own
                    """
                        .formatted(table))
                .param(OSTREL.toString())
                .update());
  }

  private <T> T as(UUID tenant, Supplier<T> work) {
    return transactions.execute(
        begun -> {
          database
              .sql("select set_config('app.tenant_id', ?, true)")
              .param(tenant == null ? "" : tenant.toString())
              .query(String.class)
              .single();
          return work.get();
        });
  }

  private List<String> names(String query) {
    return database.sql(query).query(String.class).list();
  }
}
