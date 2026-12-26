package dev.faultline.platform.messaging;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

class DatabaseSettingsIT extends MessagingTest {

  @Autowired private JdbcTemplate template;
  @Autowired private Inbox inbox;

  @Test
  void f03_batchIsOneStatement() {
    List<Integer> single = lengthsOfTheStatement(1);
    List<Integer> batch = lengthsOfTheStatement(4);

    assertThat(batch).hasSize(4).containsOnly(batch.getFirst());
    assertThat(batch.getFirst()).isGreaterThan(single.getFirst());
  }

  @Test
  void f03_inboxKnowsExactlyWhichMessagesAreNew() {
    List<UUID> messages = IntStream.range(0, 50).mapToObj(number -> UUID.randomUUID()).toList();
    List<UUID> before = messages.subList(10, 20);
    effects.inTenant(VELDMARK, () -> inbox.unseen("settings", VELDMARK, before));

    assertThat(effects.inTenant(VELDMARK, () -> inbox.unseen("settings", VELDMARK, messages)))
        .hasSize(40)
        .doesNotContainAnyElementsOf(before);
  }

  @Test
  void noSessionWaitsForEver() {
    assertThat(setting("idle_in_transaction_session_timeout")).isEqualTo("1min");
    assertThat(setting("lock_timeout")).isEqualTo("3s");
  }

  @Test
  void noStatementKeepsAPlanThatAnotherOperatorWouldGet() {
    List<Integer> kept =
        effects.inTenant(
            VELDMARK,
            () ->
                IntStream.range(0, 20)
                    .mapToObj(
                        run ->
                            template.queryForObject(
                                "select count(*) from pg_prepared_statements where name <> ?",
                                Integer.class,
                                ""))
                    .toList());

    assertThat(kept).containsOnly(0);
  }

  private List<Integer> lengthsOfTheStatement(int rows) {
    String key = freshKey();
    return effects.inTenant(
        VELDMARK,
        () -> {
          template.batchUpdate(
              """
              insert into probe_effect (tenant_id, consumer, message_id, msg_key, number)
              values (?, 'settings', ?, ?, length(current_query()))
              """,
              IntStream.range(0, rows)
                  .mapToObj(row -> new Object[] {VELDMARK, UUID.randomUUID(), key})
                  .toList());
          return template.queryForList(
              "select number from probe_effect where msg_key = ?", Integer.class, key);
        });
  }

  private String setting(String name) {
    return template.queryForObject("select current_setting(?)", String.class, name);
  }
}
