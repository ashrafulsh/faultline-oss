package dev.faultline.inventory;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.faultline.inventory.application.Dependencies;
import dev.faultline.inventory.application.ImportStore.Mode;
import dev.faultline.inventory.application.Imports;
import dev.faultline.inventory.application.Maps;
import dev.faultline.inventory.application.Relations;
import dev.faultline.inventory.application.Resources;
import dev.faultline.inventory.application.Services;
import dev.faultline.inventory.domain.Criticality;
import dev.faultline.inventory.domain.ImportFile;
import dev.faultline.inventory.domain.Kind;
import dev.faultline.inventory.domain.Lifecycle;
import dev.faultline.inventory.domain.Need;
import dev.faultline.inventory.domain.Node.Ref;
import dev.faultline.inventory.domain.Node.Type;
import dev.faultline.inventory.domain.Plan;
import dev.faultline.inventory.domain.RegionMap.Level;
import dev.faultline.inventory.domain.RelationType;
import dev.faultline.inventory.domain.Resource;
import dev.faultline.inventory.domain.Role;
import dev.faultline.inventory.domain.Service;
import dev.faultline.inventory.domain.ServiceKind;
import dev.faultline.inventory.domain.ServicePlan;
import dev.faultline.inventory.domain.ServiceState;
import dev.faultline.platform.audit.Caller;
import dev.faultline.platform.tenancy.TenantContext;
import dev.faultline.platformtest.TenantIsolation;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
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
      values (?, ?, 'CARRIED_BY', ?, ?, 1, now())
      """;

  @Autowired private Resources resources;
  @Autowired private Relations relations;
  @Autowired private Services services;
  @Autowired private Dependencies dependencies;
  @Autowired private Maps maps;
  @Autowired private Imports imports;
  @Autowired private JdbcClient database;
  @Autowired private TransactionOperations transactions;

  @Override
  protected void writeOneRowIntoEachTable(UUID tenant) {
    TenantContext.run(
        tenant,
        () -> {
          Resource region = region();
          UUID fibre = cable();
          Need need = new Need("all", 1, List.of(new Ref(Type.RESOURCE, cable())));
          dependencies.set(new Ref(Type.RESOURCE, fibre), 1, List.of(need));
          UUID site = resources.create(plan(Kind.SITE), region.id()).id();
          UUID router = resources.create(plan(Role.AGG_ROUTER), site).id();
          UUID radio = resources.create(plan(Role.GNODEB), site).id();
          Need uplink = new Need("uplink", 1, List.of(new Ref(Type.RESOURCE, router)));
          dependencies.set(new Ref(Type.RESOURCE, radio), 1, List.of(uplink));
          maps.of(region.plan().name(), Level.ELEMENT);
          Service service =
              services.create(
                  new ServicePlan(
                      "Line",
                      "VLD-" + region.id().toString().toUpperCase(Locale.ROOT).substring(0, 36),
                      ServiceKind.CUSTOMER,
                      Criticality.NORMAL,
                      ServiceState.DESIGNED,
                      null));
          dependencies.set(new Ref(Type.SERVICE, service.id()), 1, List.of(need));
          Caller.onBehalfOf(
              "somebody",
              null,
              () -> imports.begin("network.csv", "0".repeat(64), Mode.DRY_RUN, file()));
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
          assertThatThrownBy(() -> relations.create(RelationType.POWERED_BY, ours, theirs))
              .hasMessageContaining("unknown-resource");
        });
  }

  private static ImportFile file() {
    String row = String.join(",", ImportFile.COLUMNS) + "\nRegion=A,REGION,A,,,,,,,,,";
    return ImportFile.of(row.getBytes(StandardCharsets.UTF_8));
  }

  private Resource region() {
    return resources.create(plan(Kind.REGION), null);
  }

  private UUID cable() {
    return resources.create(plan(Kind.FIBRE), null).id();
  }

  private static Plan plan(Kind kind) {
    return plan(kind, null);
  }

  private static Plan plan(Role role) {
    return plan(Kind.MANAGED_ELEMENT, role);
  }

  private static Plan plan(Kind kind, Role role) {
    String name = UUID.randomUUID().toString();
    return new Plan(kind, role, name, Lifecycle.PLANNED, null, null, null, null, null);
  }
}
