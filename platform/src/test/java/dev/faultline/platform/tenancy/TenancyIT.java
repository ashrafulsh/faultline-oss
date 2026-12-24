package dev.faultline.platform.tenancy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.transaction.support.TransactionOperations;

@SpringBootTest(properties = "spring.datasource.hikari.maximum-pool-size=1")
@ContextConfiguration(initializers = ProbeServices.class)
class TenancyIT {

  private static final UUID VELDMARK = UUID.fromString("11111111-1111-7111-8111-111111111111");
  private static final UUID OSTREL = UUID.fromString("22222222-2222-7222-8222-222222222222");

  @Autowired private JdbcClient database;
  @Autowired private TransactionOperations transactions;
  @Autowired private TenantDirectory tenants;

  @Value("${spring.datasource.url}")
  private String url;

  @Value("${postgres_fault_owner}")
  private String ownerPassword;

  @AfterEach
  void removeWhatTheTestMade() {
    asOwner("drop table if exists open_table, parent_table cascade");
  }

  @Test
  void tenantOfOneTransactionIsGoneInTheNextOnTheSameConnection() {
    assertThat(TenantContext.call(VELDMARK, this::tenantOfATransaction))
        .isEqualTo(VELDMARK.toString());
    assertThat(tenantOfATransaction()).isEmpty();
    assertThat(TenantContext.call(OSTREL, this::tenantOfATransaction)).isEqualTo(OSTREL.toString());
  }

  @Test
  void anotherTenantInsideATransactionIsRefused() {
    assertThatThrownBy(
            () ->
                TenantContext.call(
                    VELDMARK,
                    () ->
                        transactions.execute(
                            begun -> TenantContext.call(OSTREL, this::tenantOfATransaction))))
        .isInstanceOf(IllegalStateException.class);
    assertThatThrownBy(
            () ->
                transactions.executeWithoutResult(
                    begun -> TenantContext.run(OSTREL, this::tenantOfATransaction)))
        .isInstanceOf(IllegalStateException.class);
  }

  @Test
  void directoryIsFilledFromTheConfigurationAndMayBeFilledAgain() {
    tenants.keep(
        List.of(
            new Tenant(OSTREL, "ostrel", "Ostrel Fiber", "Europe/Lisbon", Tenant.Status.ACTIVE)));

    assertThat(tenants.find(VELDMARK))
        .contains(
            new Tenant(
                VELDMARK,
                "veldmark",
                "Veldmark Telecom",
                "Europe/Copenhagen",
                Tenant.Status.ACTIVE));
    assertThat(tenants.known(List.of(VELDMARK, OSTREL, UUID.randomUUID())))
        .containsExactlyInAnyOrder(VELDMARK, OSTREL);
    assertThat(tenants.find(UUID.randomUUID())).isEmpty();
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "create table open_table (tenant_id uuid)",
        "create table open_table (tenant_id uuid); alter table open_table enable row level security",
        "create table platform.open_table (tenant_id uuid)",
        "create table parent_table (tenant_id uuid) partition by list (tenant_id)",
        "create table open_table (tenant_id uuid); select platform.apply_tenant_policy('open_table'); create policy everybody on open_table using (true)",
        "create view open_table as select * from probe",
        "create materialized view open_table as select * from probe; grant select on open_table to fault_app"
      })
  void f02T08_tableWithoutForcedPolicyIsRefused(String table) {
    asOwner(table);
    try {
      assertThatThrownBy(this::check)
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContainingAll("the rows of every tenant", "_table");
    } finally {
      asOwner(
          """
          drop table if exists platform.open_table;
          do $$ begin
            execute coalesce((select format('drop %s open_table', case relkind when 'v' then 'view' when 'm' then 'materialized view' else 'table' end)
                                from pg_class where oid = to_regclass('open_table')), 'select 1');
          end $$;
          """);
    }
  }

  @Test
  void f02T08_serviceDoesNotStartWithAnOpenTable() {
    asOwner("create table open_table (tenant_id uuid)");

    assertThatThrownBy(
            () ->
                new SpringApplicationBuilder(ProbeApplication.class)
                    .web(WebApplicationType.NONE)
                    .initializers(new ProbeServices())
                    .run()
                    .close())
        .rootCause()
        .hasMessageContaining("public.open_table");
  }

  @Test
  void f02T08_partitionIsProtectedByItsParentUntilSomebodyGetsARightOnIt() {
    asOwner(
        """
        create table parent_table (tenant_id uuid, day date) partition by range (day);
        select platform.apply_tenant_policy('parent_table');
        create table parent_table_1 partition of parent_table for values from ('2027-01-01') to ('2027-01-02');
        grant select on parent_table to fault_app;
        """);
    assertThatCode(this::check).doesNotThrowAnyException();

    asOwner("grant select (day) on parent_table_1 to fault_app");
    assertThatThrownBy(this::check).hasMessageContaining("public.parent_table_1");

    asOwner(
        """
        revoke select (day) on parent_table_1 from fault_app;
        grant select on parent_table_1 to fault_app;
        """);
    assertThatThrownBy(this::check).hasMessageContaining("public.parent_table_1");
  }

  @Test
  void policyForAnotherLoginIsNoWayInForTheService() {
    asOwner(
        """
        create table open_table (tenant_id uuid);
        select platform.apply_tenant_policy('open_table');
        create policy of_the_owner on open_table to fault_owner using (true);
        """);

    assertThatCode(this::check).doesNotThrowAnyException();
  }

  @Test
  void viewWithTheRightsOfTheReaderIsAllowed() {
    asOwner("create view own_rows with (security_invoker = true) as select * from probe");
    try {
      assertThatCode(this::check).doesNotThrowAnyException();
    } finally {
      asOwner("drop view own_rows");
    }
  }

  @Test
  void loginThatOwnsTheTablesOrPassesByThePoliciesIsRefused() {
    var asOwner = JdbcClient.create(new DriverManagerDataSource(url, "fault_owner", ownerPassword));

    assertThatThrownBy(() -> new TenantTables(asOwner).requireProtection())
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("fault_owner");
  }

  @Test
  void everyExceptionNamesATableAndGivesAReason() {
    assertThat(TenantTables.exceptions())
        .containsExactly("tenant_ref")
        .allSatisfy(
            table ->
                assertThat(
                        database
                            .sql("select to_regclass(?) is not null")
                            .param(table)
                            .query(Boolean.class)
                            .single())
                    .isTrue());
  }

  private void check() {
    new TenantTables(database).requireProtection();
  }

  private String tenantOfATransaction() {
    return transactions.execute(
        begun ->
            database
                .sql("select coalesce(current_setting('app.tenant_id', true), '')")
                .query(String.class)
                .single());
  }

  private void asOwner(String statements) {
    try (var connection = DriverManager.getConnection(url, "fault_owner", ownerPassword);
        var work = connection.createStatement()) {
      work.execute(statements);
    } catch (SQLException refused) {
      throw new IllegalStateException(refused);
    }
  }
}
