package dev.faultline.platform.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import dev.faultline.platform.tenancy.Tenant;
import dev.faultline.platform.tenancy.TenantContext;
import dev.faultline.platform.tenancy.TenantDirectory;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;

class OutboxIT extends MessagingTest {

  @Autowired private TransactionTemplate transaction;
  @Autowired private TenantDirectory tenants;

  @Test
  void f03T02_changeThatFailsLeavesNoRowAndNoMessage() {
    String key = freshKey();

    assertThatThrownBy(
            () ->
                effects.inTenant(
                    VELDMARK,
                    () -> {
                      outbox.add(numbered(key, 3));
                      throw new IllegalStateException("the change failed");
                    }))
        .hasMessage("the change failed");
    publish(VELDMARK, List.of(event(key, 99, 0)));

    awaitEffects(key, 1);
    assertThat(effects.numbers(VELDMARK, key)).containsExactly(99);
    assertThat(rows(VELDMARK, key)).isOne();
  }

  @Test
  void messageOutsideATransactionOrWithoutATenantIsRefused() {
    List<Event> events = numbered(freshKey(), 1);

    assertThatThrownBy(() -> TenantContext.run(VELDMARK, () -> outbox.add(events)))
        .hasMessageContaining("transaction");
    assertThatThrownBy(() -> outbox.add(events)).isInstanceOf(IllegalStateException.class);
  }

  @Test
  void keyOfAnotherTenantIsRefused() {
    List<Event> events = numbered(freshKey(), 1);

    assertThatThrownBy(() -> publish(OSTREL, events)).hasMessageContaining("tenant");
  }

  @Test
  void payloadAboveOneMegabyteIsRefusedWhenItIsWritten() {
    String key = freshKey();
    Event large =
        new Event(
            Effects.TOPIC,
            key,
            "probe-noted",
            1,
            java.time.Instant.EPOCH,
            "x".repeat(2 * 1024 * 1024));

    assertThatThrownBy(() -> publish(VELDMARK, List.of(large)))
        .hasMessageContaining("1,000,000 bytes");
    assertThat(rows(VELDMARK, key)).isZero();
  }

  @Test
  void payloadLeavesExactlyAsItWasMeasured() {
    String key = freshKey();
    List<Double> numbers = List.of(1.0, 2.5, 1e300);
    Event event =
        new Event(
            "fault.never-sent.v1",
            key,
            "numbers",
            1,
            java.time.Instant.EPOCH,
            Map.of("numbers", numbers));

    boolean same =
        effects.inTenant(
            VELDMARK,
            () -> {
              outbox.add(List.of(event));
              return database
                  .sql(
                      """
                      select octet_length(payload::text) = payload_bytes
                             and payload::text = '{"numbers":[1.0,2.5,1.0E300]}'
                        from outbox_event where msg_key = ?
                      """)
                  .param(key)
                  .query(Boolean.class)
                  .single();
            });

    assertThat(same).isTrue();
    asOwner("update outbox_event set published_at = now() where msg_key = ?", key);
  }

  @Test
  void tenantWhoseRowsAreLockedDoesNotKeepTheOthersFromBeingTidied() throws SQLException {
    String locked = freshKey();
    String other = OSTREL + ":" + UUID.randomUUID();
    awaitSent(publish(VELDMARK, numbered(locked, 1)));
    publish(OSTREL, List.of(event(other, 1, 0)));
    await().atMost(PATIENCE).until(() -> effects.numbers(OSTREL, other).size() == 1);
    Clock inTwoDays = Clock.offset(Clock.systemUTC(), Duration.ofDays(2));

    try (Connection holder = DriverManager.getConnection(url, "fault_owner", ownerPassword);
        PreparedStatement lock =
            holder.prepareStatement("select 1 from outbox_event where msg_key = ? for update")) {
      holder.setAutoCommit(false);
      actFor(VELDMARK, holder);
      lock.setString(1, locked);
      lock.execute();
      new Housekeeping(database, transaction, tenants, inTwoDays).tidy();
      holder.rollback();
    }

    assertThat(rows(VELDMARK, locked)).isOne();
    assertThat(rows(OSTREL, other)).isZero();
  }

  @Test
  void storedAnswersOfPostsAreForgottenAfterADay() {
    String old = UUID.randomUUID().toString();
    String young = UUID.randomUUID().toString();
    for (UUID tenant : List.of(VELDMARK, Tenant.PLATFORM)) {
      answered(tenant, old, "24 hours 1 minute");
      answered(tenant, young, "23 hours");
    }

    new Housekeeping(database, transaction, tenants, Clock.systemUTC()).tidy();

    assertThat(List.of(VELDMARK, Tenant.PLATFORM))
        .allSatisfy(
            tenant ->
                assertThat(
                        effects.inTenant(
                            tenant,
                            () ->
                                database
                                    .sql("select key from idempotency_key where key in (?, ?)")
                                    .params(old, young)
                                    .query(String.class)
                                    .list()))
                    .containsExactly(young));
  }

  private void answered(UUID tenant, String key, String age) {
    effects.inTenant(
        tenant,
        () ->
            database
                .sql(
                    """
                    insert into idempotency_key
                      (tenant_id, actor, key, request_hash, status, headers, body, created_at)
                    values (?, 'somebody', ?, '', 201, '{}', '', now() - ?::interval)
                    """)
                .params(tenant, key, age)
                .update());
  }

  @Test
  void f03T09_anotherTenantSeesNoRowOfTheOutbox() {
    String key = freshKey();
    publish(VELDMARK, numbered(key, 2));

    assertThat(rows(VELDMARK, key)).isEqualTo(2);
    assertThat(rows(OSTREL, key)).isZero();
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "select * from probe_effect",
        "select * from inbox_message",
        "select * from tenant_ref",
        "delete from outbox_event",
        "update outbox_event set payload = '{}'",
        "update outbox_event set tenant_id = gen_random_uuid()",
        "insert into outbox_event (id, broker, tenant_id) values (gen_random_uuid(), 'KAFKA', gen_random_uuid())"
      })
  void f03T09_relayMayOnlyReadAndMarkTheOutbox(String statement) throws SQLException {
    try (Connection connection = asRelay();
        Statement relay = connection.createStatement()) {
      assertThatThrownBy(() -> relay.execute(statement))
          .isInstanceOf(SQLException.class)
          .extracting(refused -> ((SQLException) refused).getSQLState())
          .isEqualTo("42501");
    }
  }

  private long rows(UUID tenant, String key) {
    return effects.inTenant(
        tenant,
        () ->
            database
                .sql("select count(*) from outbox_event where msg_key = ?")
                .param(key)
                .query(Long.class)
                .single());
  }
}
