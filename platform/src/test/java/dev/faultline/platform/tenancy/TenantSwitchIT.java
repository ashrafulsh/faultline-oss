package dev.faultline.platform.tenancy;

import static dev.faultline.platformtest.TestIdentity.OSTREL;
import static dev.faultline.platformtest.TestIdentity.VELDMARK;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.transaction.support.TransactionOperations;

@SpringBootTest
@ContextConfiguration(initializers = ProbeServices.class)
class TenantSwitchIT {

  @Autowired private JdbcClient database;
  @Autowired private TransactionOperations transactions;
  @Autowired private TenantSwitch tenants;

  @Test
  void partOfATransactionActsForAnotherTenantAndTheRestDoesNot() {
    List<String> seen =
        TenantContext.call(
            VELDMARK,
            () ->
                transactions.execute(
                    begun ->
                        List.of(
                            tenant(), tenants.call(OSTREL, this::tenant), tenant(), context())));

    assertThat(seen)
        .containsExactly(
            VELDMARK.toString(), OSTREL.toString(), VELDMARK.toString(), VELDMARK.toString());
  }

  @Test
  void aTransactionWithoutATenantHasNoneAfterwards() {
    assertThat(
            transactions.<List<String>>execute(
                begun -> List.of(tenants.call(OSTREL, this::tenant), tenant(), context())))
        .containsExactly(OSTREL.toString(), "", "");
  }

  @Test
  void aFailureInsideLeavesTheTenantOfTheTransaction() {
    String afterwards =
        TenantContext.call(
            VELDMARK,
            () ->
                transactions.execute(
                    begun -> {
                      assertThatThrownBy(
                              () ->
                                  tenants.call(
                                      OSTREL,
                                      () -> {
                                        throw new IllegalArgumentException("on purpose");
                                      }))
                          .isInstanceOf(IllegalArgumentException.class);
                      return tenant();
                    }));

    assertThat(afterwards).isEqualTo(VELDMARK.toString());
  }

  @Test
  void aFailureOfTheDatabaseInsideStaysTheReason() {
    assertThatThrownBy(
            () ->
                transactions.executeWithoutResult(
                    begun ->
                        tenants.call(
                            OSTREL,
                            () -> database.sql("select 1 / 0").query(Integer.class).single())))
        .hasStackTraceContaining("division by zero");
  }

  @Test
  void withoutATransactionThereIsNothingToSwitch() {
    assertThatThrownBy(() -> tenants.call(OSTREL, this::tenant))
        .isInstanceOf(IllegalStateException.class);
  }

  private String context() {
    return TenantContext.current().map(Object::toString).orElse("");
  }

  private String tenant() {
    return database
        .sql("select coalesce(current_setting('app.tenant_id', true), '')")
        .query(String.class)
        .single();
  }
}
