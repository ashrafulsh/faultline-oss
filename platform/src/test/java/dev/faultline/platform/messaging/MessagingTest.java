package dev.faultline.platform.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import dev.faultline.platformtest.LocalService;
import java.io.IOException;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;
import org.apache.kafka.clients.admin.NewTopic;
import org.junit.jupiter.api.AfterEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.KafkaAdmin;
import org.springframework.test.context.ContextConfiguration;

@SpringBootTest
@ContextConfiguration(initializers = MessagingServices.class)
abstract class MessagingTest {

  static final UUID VELDMARK = UUID.fromString("11111111-1111-7111-8111-111111111111");
  static final UUID OSTREL = UUID.fromString("22222222-2222-7222-8222-222222222222");
  static final Duration PATIENCE = Duration.ofSeconds(30);

  @Autowired Outbox outbox;
  @Autowired Effects effects;
  @Autowired Relays relays;
  @Autowired JdbcClient database;

  @Value("${spring.datasource.url}")
  String url;

  @Value("${postgres_fault_relay}")
  String relayPassword;

  @Value("${postgres_fault_owner}")
  String ownerPassword;

  @AfterEach
  void bringEverythingBack() {
    LocalService.POSTGRES.resume();
    LocalService.KAFKA.resume();
    relays.start();
  }

  Connection asRelay() throws SQLException {
    return DriverManager.getConnection(url, "fault_relay", relayPassword);
  }

  List<UUID> publish(UUID tenant, List<Event> events) {
    return effects.inTenant(tenant, () -> outbox.add(events));
  }

  long waiting(List<UUID> messages) {
    return effects.inTenant(
        VELDMARK,
        () ->
            database
                .sql("select count(*) from outbox_event where id = any(?) and published_at is null")
                .param(messages.toArray(UUID[]::new))
                .query(Long.class)
                .single());
  }

  void asOwner(String statement, Object value) {
    try (Connection owner = DriverManager.getConnection(url, "fault_owner", ownerPassword);
        PreparedStatement work = owner.prepareStatement(statement)) {
      actFor(VELDMARK, owner);
      work.setObject(1, value);
      assertThat(work.executeUpdate()).isOne();
    } catch (SQLException refused) {
      throw new IllegalStateException(refused);
    }
  }

  static void actFor(UUID tenant, Connection connection) throws SQLException {
    try (PreparedStatement setting =
        connection.prepareStatement("select set_config('app.tenant_id', ?, false)")) {
      setting.setString(1, tenant.toString());
      setting.execute();
    }
  }

  static long rowsOfAllTenants(String key) {
    try {
      return Long.parseLong(
          LocalService.POSTGRES
              .container()
              .execInContainer(
                  "psql",
                  "-U",
                  "postgres",
                  "-d",
                  "fl_fault",
                  "-tAc",
                  "select count(*) from probe_effect where msg_key = '" + key + "'")
              .getStdout()
              .strip());
    } catch (IOException | InterruptedException unread) {
      throw new IllegalStateException(unread);
    }
  }

  void awaitSent(List<UUID> messages) {
    await().atMost(PATIENCE).until(() -> waiting(messages) == 0);
  }

  void awaitEffects(String key, int count) {
    await().atMost(PATIENCE).until(() -> effects.numbers(VELDMARK, key).size() >= count);
  }

  static String freshKey() {
    return VELDMARK + ":" + UUID.randomUUID();
  }

  static Event event(String key, int number, int failures) {
    return new Event(
        Effects.TOPIC,
        key,
        "probe-noted",
        1,
        Instant.parse("2027-01-16T09:00:00Z"),
        new Effects.Data(number, failures));
  }

  static List<Event> numbered(String key, int count) {
    return IntStream.range(0, count).mapToObj(number -> event(key, number, 0)).toList();
  }

  static List<Integer> upTo(int count) {
    return IntStream.range(0, count).boxed().toList();
  }

  @TestConfiguration(proxyBeanMethods = false)
  static class Topics {

    @Bean
    KafkaAdmin.NewTopics probeTopics() {
      return new KafkaAdmin.NewTopics(
          topic(Effects.TOPIC), topic(DeadLetterTopics.name(Effects.TOPIC, "loser")));
    }

    private static NewTopic topic(String name) {
      return TopicBuilder.name(name).partitions(3).replicas(1).build();
    }
  }
}
