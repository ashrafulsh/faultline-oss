package dev.faultline.inventory;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.faultline.inventory.application.Relations;
import dev.faultline.inventory.application.Resources;
import dev.faultline.inventory.domain.Kind;
import dev.faultline.inventory.domain.Lifecycle;
import dev.faultline.inventory.domain.Plan;
import dev.faultline.inventory.domain.RelationType;
import dev.faultline.inventory.domain.Resource;
import dev.faultline.platform.tenancy.TenantContext;
import dev.faultline.platformtest.TenantIsolation;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.transaction.support.TransactionOperations;

@ContextConfiguration(initializers = InventoryServices.class)
class TenantIsolationIT extends TenantIsolation {

  private static final String NAMED =
      """
      insert into resource_external_ref (tenant_id, resource_id, scheme, value, valid_from)
      values (?, ?, 'HOSTNAME', gen_random_uuid()::text, now())
      """;
  private static final String JOINED =
      """
      insert into resource_relation (id, tenant_id, type, from_id, to_id, version, created_at)
      values (?, ?, 'DEPENDS_ON', ?, ?, 1, now())
      """;

  @Autowired private Resources resources;
  @Autowired private Relations relations;
  @Autowired private JdbcClient database;
  @Autowired private TransactionOperations transactions;

  @Override
  protected void writeOneRowIntoEachTable(UUID tenant) {
    TenantContext.run(
        tenant,
        () -> {
          Resource region = region();
          UUID fibre = cable();
          relations.create(RelationType.DEPENDS_ON, fibre, region.id());
          transactions.executeWithoutResult(
              begun -> {
                writeSharedRows(tenant);
                database.sql(NAMED).params(tenant, region.id()).update();
              });
        });
  }

  @Test
  void f05T08_relationToAResourceOfAnotherTenantIsRefusedByTheDatabaseItself() {
    UUID theirs = TenantContext.call(OSTREL, () -> region().id());
    TenantContext.run(
        VELDMARK,
        () -> {
          UUID ours = region().id();
          assertThatThrownBy(
                  () ->
                      transactions.executeWithoutResult(
                          begun ->
                              database
                                  .sql(JOINED)
                                  .params(UUID.randomUUID(), VELDMARK, ours, theirs)
                                  .update()))
              .rootCause()
              .hasMessageContaining("foreign key");
          assertThatThrownBy(() -> relations.create(RelationType.DEPENDS_ON, ours, theirs))
              .hasMessageContaining("unknown-resource");
        });
  }

  private Resource region() {
    return resources.create(plan(Kind.REGION), null);
  }

  private UUID cable() {
    return resources.create(plan(Kind.FIBRE), null).id();
  }

  private static Plan plan(Kind kind) {
    String name = UUID.randomUUID().toString();
    return new Plan(kind, null, name, Lifecycle.PLANNED, null, null, null, null, null);
  }
}
