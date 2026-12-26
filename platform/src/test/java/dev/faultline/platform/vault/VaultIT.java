package dev.faultline.platform.vault;

import static dev.faultline.platformtest.TestIdentity.OSTREL;
import static dev.faultline.platformtest.TestIdentity.VELDMARK;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.faultline.platform.tenancy.ProbeServices;
import dev.faultline.platform.tenancy.TenantContext;
import dev.faultline.platform.vault.FieldCipher.Place;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionOperations;

class VaultIT {

  private static final String FIRST = "kek-1=" + "1a".repeat(32);
  private static final String SECOND = "kek-2=" + "2b".repeat(32);
  private static final String NEWEST_IS_2 = "faultline.vault.key=2";

  private record Secret(String first, String second) {}

  @AfterEach
  void removeTheRows() {
    try (ConfigurableApplicationContext service = start()) {
      Stream.of(VELDMARK, OSTREL)
          .forEach(tenant -> inTransaction(service, tenant, "delete from probe_secret"));
    }
  }

  @Test
  void f08T01_rowsOfEveryTenantMoveToTheNewestKey() {
    List<UUID> rows = Stream.generate(UUID::randomUUID).limit(250).toList();
    UUID other = UUID.randomUUID();
    try (ConfigurableApplicationContext service = start("faultline.vault.key=1", FIRST)) {
      rows.forEach(row -> keep(service, VELDMARK, row, "text of " + row));
      keep(service, OSTREL, other, "text of ostrel");
    }

    try (ConfigurableApplicationContext service = start(NEWEST_IS_2, FIRST, SECOND)) {
      service.getBean(Rewrap.class).all();

      FieldCipher cipher = service.getBean(FieldCipher.class);
      assertThat(rows)
          .allSatisfy(
              row -> {
                Secret secret = read(service, VELDMARK, row);
                assertThat(secret.first()).startsWith("v2:");
                assertThat(secret.second()).isNull();
                assertThat(cipher.decrypt(secret.first(), place(VELDMARK, row)))
                    .asString()
                    .isEqualTo("text of " + row);
              });
      assertThat(read(service, OSTREL, other).first()).startsWith("v2:");
    }

    try (ConfigurableApplicationContext service = start(NEWEST_IS_2, SECOND)) {
      assertThat(service.isRunning()).isTrue();
    }
  }

  @Test
  void aRowThatCannotBeReadStaysAndTheOthersMove() {
    UUID good = new UUID(2, 2);
    UUID bad = new UUID(1, 1);
    try (ConfigurableApplicationContext service = start("faultline.vault.key=1", FIRST)) {
      keep(service, VELDMARK, good, "text");
      keep(service, VELDMARK, bad, "text");
      inTransaction(
          service,
          VELDMARK,
          "update probe_secret set first_enc = (select first_enc from probe_secret where id = '%s') where id = '%s'"
              .formatted(good, bad));
    }

    try (ConfigurableApplicationContext service = start(NEWEST_IS_2, FIRST, SECOND)) {
      service.getBean(Rewrap.class).all();

      assertThat(read(service, VELDMARK, good).first()).startsWith("v2:");
      assertThat(read(service, VELDMARK, bad).first()).startsWith("v1:");
    }
  }

  @Test
  void serviceWithoutTheNewestKeyDoesNotStart() {
    assertThatThrownBy(() -> start(NEWEST_IS_2, FIRST)).rootCause().hasMessageContaining("kek-2");
  }

  @Test
  void serviceDoesNotStartWhileRowsNeedAKeyThatIsGone() {
    try (ConfigurableApplicationContext service = start("faultline.vault.key=1", FIRST)) {
      keep(service, OSTREL, UUID.randomUUID(), "text");
    }

    assertThatThrownBy(() -> start(NEWEST_IS_2, SECOND)).rootCause().hasMessageContaining("kek-1");
  }

  @Test
  void aKeyOfAnotherLengthIsRefusedWithoutBeingShown() {
    assertThatThrownBy(() -> start("faultline.vault.key=1", "kek-1=abcdef"))
        .rootCause()
        .hasMessageContaining("kek-1")
        .hasMessageNotContaining("abcdef");
  }

  private static ConfigurableApplicationContext start(String... settings) {
    return new SpringApplicationBuilder(VaultApplication.class)
        .initializers(new ProbeServices())
        .properties(settings)
        .run("--server.port=0");
  }

  private static Place place(UUID tenant, UUID row) {
    return new Place(tenant, "probe_secret", "first_enc", row);
  }

  private static void keep(
      ConfigurableApplicationContext service, UUID tenant, UUID row, String text) {
    String hidden =
        service
            .getBean(FieldCipher.class)
            .encrypt(text.getBytes(StandardCharsets.UTF_8), place(tenant, row));
    inTransaction(
        service,
        tenant,
        "insert into probe_secret (id, tenant_id, first_enc) values ('%s', '%s', '%s')"
            .formatted(row, tenant, hidden));
  }

  private static void inTransaction(
      ConfigurableApplicationContext service, UUID tenant, String statement) {
    TenantContext.run(
        tenant,
        () ->
            service
                .getBean(TransactionOperations.class)
                .executeWithoutResult(
                    begun -> service.getBean(JdbcClient.class).sql(statement).update()));
  }

  private static Secret read(ConfigurableApplicationContext service, UUID tenant, UUID row) {
    return TenantContext.call(
        tenant,
        () ->
            service
                .getBean(TransactionOperations.class)
                .execute(
                    begun ->
                        service
                            .getBean(JdbcClient.class)
                            .sql(
                                "select first_enc as first, second_enc as second from probe_secret where id = ?")
                            .param(row)
                            .query(Secret.class)
                            .single()));
  }
}
