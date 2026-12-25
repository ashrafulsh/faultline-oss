package dev.faultline.platform.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import dev.faultline.platform.telemetry.Lag;
import dev.faultline.platformtest.LocalService;
import dev.faultline.platformtest.RoundTrips;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sql.DataSource;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.TransactionListing;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.clients.producer.RecordMetadata;
import org.apache.kafka.common.errors.UnknownTopicOrPartitionException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.boot.health.contributor.Status;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.core.ProducerFactory;
import org.springframework.kafka.support.ProducerListener;

class RelayIT extends MessagingTest {

  @Autowired private ProducerFactory<String, String> producers;

  @Autowired
  @Qualifier("messagingHealthIndicator")
  private HealthIndicator health;

  private final AtomicInteger sentByTheRelayOfTheTest = new AtomicInteger();

  @BeforeEach
  void kafkaHasHandledATransaction() {
    awaitSent(publish(VELDMARK, numbered(freshKey(), 1)));
  }

  @Test
  void f03T03_relayThatDiesBetweenSendAndMarkSendsAgainAndTheEffectStaysOne() throws SQLException {
    relays.stop();
    String key = freshKey();
    List<UUID> messages = publish(VELDMARK, numbered(key, 100));

    try (Connection connection = asRelay()) {
      Relay relay = relay();
      try (Statement noWriting = connection.createStatement()) {
        noWriting.execute("set default_transaction_read_only = on");
      }
      assertThatThrownBy(() -> relay.relayOnce(connection)).isInstanceOf(SQLException.class);
    }
    awaitEffects(key, 100);
    assertThat(waiting(messages)).isEqualTo(100);
    relays.start();
    awaitSent(messages);

    await()
        .during(Duration.ofSeconds(2))
        .atMost(PATIENCE)
        .until(() -> effects.numbers(VELDMARK, key).size() == 100);
    assertThat(effects.numbers(VELDMARK, key)).containsExactlyElementsOf(upTo(100));
  }

  @Test
  void f03T04_messagesOfOneKeyWaitBehindTheOneThatWasRefused() throws SQLException {
    relays.stop();
    String key = freshKey();
    String other = freshKey();
    List<UUID> three =
        publish(VELDMARK, List.of(event(key, 1, 0), event(key, 2, 0), event(key, 3, 0)));
    makeTooLarge(three.get(1));
    publish(VELDMARK, numbered(other, 5));

    try (Connection connection = asRelay()) {
      Relay relay = relay();
      relay.relayOnce(connection);
      relay.relayOnce(connection);
    }

    awaitEffects(other, 5);
    awaitEffects(key, 1);
    assertThat(effects.numbers(VELDMARK, key)).containsExactly(1);
    assertThat(waiting(three)).isEqualTo(2);

    makeSmall(three.get(1));
    relays.start();
    awaitEffects(key, 3);
    assertThat(effects.numbers(VELDMARK, key)).containsExactly(1, 2, 3);
  }

  @ParameterizedTest
  @ValueSource(strings = {"fault.nobody-made-this.v1", "intake.raw-event.v1"})
  void topicThatIsMissingOrForbiddenHoldsBackOnlyItsOwnMessages(String topic) {
    deleteTheOneNobodyMade();
    String key = freshKey();
    Event lost = new Event(topic, key, "lost", 1, Instant.EPOCH, Map.of());
    List<UUID> held = publish(VELDMARK, List.of(lost));

    publish(VELDMARK, numbered(key, 5));

    awaitEffects(key, 5);
    assertThat(waiting(held)).isOne();
    asOwner("update outbox_event set published_at = now() where id = ?", held.getFirst());
  }

  private static void deleteTheOneNobodyMade() {
    try (Admin admin = LocalService.kafka().admin()) {
      admin.deleteTopics(List.of("fault.nobody-made-this.v1")).all().get();
      await()
          .atMost(PATIENCE)
          .until(() -> !admin.listTopics().names().get().contains("fault.nobody-made-this.v1"));
    } catch (ExecutionException goneAlready) {
      assertThat(goneAlready).hasCauseInstanceOf(UnknownTopicOrPartitionException.class);
    } catch (InterruptedException stopped) {
      throw new IllegalStateException(stopped);
    }
  }

  @Test
  void f03T12_orderOnTheTopicIsTheOrderOfTheCommits() throws Exception {
    String key = freshKey();
    CountDownLatch firstHoldsTheKey = new CountDownLatch(1);
    try (ExecutorService writers = Executors.newVirtualThreadPerTaskExecutor()) {
      Future<?> slow =
          writers.submit(
              () ->
                  effects.inTenant(
                      VELDMARK,
                      () -> {
                        lock(key);
                        firstHoldsTheKey.countDown();
                        pause(Duration.ofSeconds(1));
                        return outbox.add(List.of(event(key, 1, 0)));
                      }));
      firstHoldsTheKey.await();
      Future<?> quick =
          writers.submit(
              () ->
                  effects.inTenant(
                      VELDMARK,
                      () -> {
                        lock(key);
                        return outbox.add(List.of(event(key, 2, 0)));
                      }));
      slow.get();
      quick.get();
    }

    awaitEffects(key, 2);
    assertThat(effects.numbers(VELDMARK, key)).containsExactly(1, 2);
  }

  @Test
  void messagesWaitWhileKafkaIsAwayAndThenComeInOrder() {
    String key = freshKey();
    LocalService.KAFKA.pause();
    List<UUID> messages = publish(VELDMARK, numbered(key, 1_200));
    pause(Duration.ofSeconds(8));
    assertThat(waiting(messages)).isEqualTo(1_200);

    LocalService.KAFKA.resume();

    awaitSent(messages);
    awaitEffects(key, 1_200);
    assertThat(effects.numbers(VELDMARK, key)).containsExactlyElementsOf(upTo(1_200));
    assertThat(namesOfTheRelayInKafka()).containsExactly("fault-relay-0");
  }

  private List<String> namesOfTheRelayInKafka() {
    try (Admin admin = LocalService.kafka().admin()) {
      return admin.listTransactions().all().get().stream()
          .map(TransactionListing::transactionalId)
          .filter(name -> name.startsWith("fault-relay-"))
          .toList();
    } catch (InterruptedException | ExecutionException unread) {
      throw new IllegalStateException(unread);
    }
  }

  @Test
  void largeMessagesGoInSeveralBatches() throws SQLException {
    awaitNothingWaits();
    relays.stop();
    String key = freshKey();
    Map<String, Object> large = Map.of("number", 1, "failures", 0, "more", "x".repeat(900_000));
    Event event = new Event(Effects.TOPIC, key, "probe-noted", 1, Instant.EPOCH, large);
    List<UUID> twelve = publish(VELDMARK, Collections.nCopies(12, event));

    try (Connection connection = asRelay()) {
      Relay relay = relay();
      relay.relayOnce(connection);
      assertThat(waiting(twelve)).isEqualTo(2);
      relay.relayOnce(connection);
      assertThat(waiting(twelve)).isZero();
    }
  }

  @Test
  void lagIsTheAgeOfTheFirstMessageThatWaits() {
    relays.stop();
    Instant written = Instant.now();
    publish(VELDMARK, numbered(freshKey(), 3));
    Clock later = Clock.offset(Clock.systemUTC(), Duration.ofMinutes(5));
    Lag lag = new Lag(later);
    Relay relay = relay(new RoundTrips(), later, lag);

    Thread running = Thread.ofPlatform().start(relay);
    await().atMost(PATIENCE).until(() -> lag.now().isPositive());
    running.interrupt();

    assertThat(lag.now())
        .isBetween(Duration.ofMinutes(5), Duration.between(written, Instant.now()).plusMinutes(6));
  }

  @Test
  void lagGrowsWhileTheDatabaseRefusesTheRelay() {
    Lag lag = new Lag(Clock.systemUTC());
    Relay blind =
        new Relay(
            "KAFKA",
            () -> {
              throw new SQLException("no way in");
            },
            waiting -> {
              throw new AssertionError("nothing can be read");
            },
            Clock.systemUTC(),
            lag);
    Thread running = Thread.ofPlatform().start(blind);
    await().atMost(PATIENCE).until(() -> lag.now().toMillis() > 1_500);
    running.interrupt();
  }

  @Test
  void healthIsDownWhileNoRelayRuns() {
    assertThat(health.health().getStatus()).isEqualTo(Status.UP);
    relays.stop();
    assertThat(health.health().getStatus()).isEqualTo(Status.DOWN);
    relays.start();
    assertThat(health.health().getStatus()).isEqualTo(Status.UP);
  }

  @Test
  void onlyOneRelaySends() throws SQLException {
    try (Connection connection = asRelay()) {
      Relay second = relay();
      await().atMost(PATIENCE).until(() -> !second.takesTheLead(connection));
      relays.stop();
      await().atMost(PATIENCE).until(() -> second.takesTheLead(connection));
    }
  }

  @Test
  void secondRelaySendsNothingUntilTheFirstIsGone() throws InterruptedException {
    awaitNothingWaits();
    Thread second = Thread.ofPlatform().start(relay());
    try {
      awaitSent(publish(VELDMARK, numbered(freshKey(), 100)));
      assertThat(sentByTheRelayOfTheTest).hasValue(0);

      relays.stop();
      awaitSent(publish(VELDMARK, numbered(freshKey(), 100)));
      assertThat(sentByTheRelayOfTheTest).hasValue(100);
    } finally {
      second.interrupt();
      second.join();
    }
  }

  @Test
  void f03_oneRowAndAFullBatchNeedTheSameRoundTrips() throws SQLException {
    awaitNothingWaits();
    relays.stop();
    RoundTrips trips = new RoundTrips();
    Relay relay = relay(trips);
    try (Connection connection =
        trips
            .watching((DataSource) new DriverManagerDataSource(url, "fault_relay", relayPassword))
            .getConnection()) {
      publish(VELDMARK, numbered(freshKey(), 1));
      List<String> one = trips.during(() -> relay.relayOnce(connection));
      List<UUID> batch = publish(VELDMARK, numbered(freshKey(), 500));
      List<String> full = trips.during(() -> relay.relayOnce(connection));

      assertThat(waiting(batch)).isZero();
      assertThat(full).isEqualTo(one).hasSize(4);
    }
  }

  private void awaitNothingWaits() {
    await()
        .atMost(PATIENCE)
        .until(
            () -> {
              try (Connection connection = asRelay();
                  var answer =
                      connection
                          .createStatement()
                          .executeQuery(
                              "select count(*) from outbox_event where published_at is null")) {
                return answer.next() && answer.getInt(1) == 0;
              }
            });
  }

  private Relay relay() {
    return relay(new RoundTrips());
  }

  private Relay relay(RoundTrips trips) {
    return relay(trips, Clock.systemUTC(), new Lag(Clock.systemUTC()));
  }

  private Relay relay(RoundTrips trips, Clock clock, Lag lag) {
    Map<String, Object> settings = new HashMap<>(producers.getConfigurationProperties());
    DefaultKafkaProducerFactory<String, String> transactional =
        new DefaultKafkaProducerFactory<>(settings);
    transactional.setTransactionIdPrefix("fault-test-relay-" + UUID.randomUUID() + "-");
    KafkaTemplate<String, String> kafka = new KafkaTemplate<>(trips.watching(transactional));
    kafka.setProducerListener(
        new ProducerListener<>() {
          @Override
          public void onSuccess(ProducerRecord<String, String> sent, RecordMetadata place) {
            sentByTheRelayOfTheTest.incrementAndGet();
          }
        });
    return new Relay("KAFKA", this::asRelay, new KafkaSender(kafka), clock, lag);
  }

  private void lock(String key) {
    database
        .sql("select pg_advisory_xact_lock(hashtext(?))::text")
        .param(key)
        .query(String.class)
        .single();
  }

  private void makeTooLarge(UUID message) {
    asOwner(
        "update outbox_event set payload = json_build_object('number', 2, 'failures', 0, 'more', repeat('x', 1500000)) where id = ?",
        message);
  }

  private void makeSmall(UUID message) {
    asOwner(
        "update outbox_event set payload = (payload::jsonb - 'more')::json where id = ?", message);
  }

  private static void pause(Duration time) {
    try {
      Thread.sleep(time);
    } catch (InterruptedException stopped) {
      Thread.currentThread().interrupt();
    }
  }
}
