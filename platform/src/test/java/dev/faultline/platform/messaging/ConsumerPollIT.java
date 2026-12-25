package dev.faultline.platform.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import dev.faultline.platform.Uuid7;
import dev.faultline.platformtest.LocalService;
import dev.faultline.platformtest.RoundTrips;
import io.micrometer.core.instrument.MeterRegistry;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.consumer.MockConsumer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.kafka.core.KafkaTemplate;

@Import(RoundTrips.class)
class ConsumerPollIT extends MessagingTest {

  private static final MessageWork.Source SOURCE =
      new MessageWork.Source("kafka", Effects.TOPIC, Effects.GROUP);

  private static final TopicPartition ONE = new TopicPartition(Effects.TOPIC, 0);

  @Autowired private RoundTrips trips;
  @Autowired private MessageWork work;
  @Autowired private MeterRegistry metrics;
  @Autowired private KafkaTemplate<String, String> kafka;

  @Test
  void f03_oneAndFiveHundredMessagesNeedTheSameRoundTrips() {
    List<ConsumerRecord<String, String>> first = records(freshKey(), 0, 1);
    List<ConsumerRecord<String, String>> full = records(freshKey(), 0, 500);

    List<String> one = trips.during(() -> poll(first));
    List<String> many = trips.during(() -> poll(full));

    assertThat(many).isEqualTo(one).hasSize(3);
  }

  @Test
  void f03_onlyTheNewMessagesOfAPollTakeEffect() {
    String key = freshKey();
    List<ConsumerRecord<String, String>> all = records(key, 0, 500);

    poll(all.subList(200, 300));
    assertThat(effects.numbers(VELDMARK, key)).hasSize(100);
    poll(all);
    assertThat(effects.numbers(VELDMARK, key)).hasSize(500);
    poll(Stream.concat(all.stream(), all.stream()).toList());

    assertThat(effects.numbers(VELDMARK, key))
        .containsExactlyInAnyOrderElementsOf(upTo(500))
        .startsWith(200);
  }

  @Test
  void onePollKeepsTheRecordsOfEachTenantApartEvenWithTheSameId() {
    String ofVeldmark = freshKey();
    String ofOstrel = OSTREL + ":" + UUID.randomUUID();
    ConsumerRecord<String, String> first = record(ofVeldmark, 1);
    ConsumerRecord<String, String> second = record(ofOstrel, 2);
    second.headers().remove(Headers.TENANT_ID);
    second.headers().add(Headers.TENANT_ID, OSTREL.toString().getBytes(StandardCharsets.UTF_8));
    second.headers().remove(Headers.MESSAGE_ID);
    second.headers().add(first.headers().lastHeader(Headers.MESSAGE_ID));

    poll(List.of(first, second));

    assertThat(effects.numbers(VELDMARK, ofVeldmark)).containsExactly(1);
    assertThat(effects.numbers(OSTREL, ofOstrel)).containsExactly(2);
    assertThat(effects.numbers(VELDMARK, ofOstrel)).isEmpty();
  }

  @Test
  void messageHandledTwiceAtTheSameMomentTakesEffectOnce() {
    for (int round = 0; round < 20; round++) {
      String key = freshKey();
      List<Message> message = records(key, 0, 1).stream().map(Headers::read).toList();
      Runnable handling = () -> work.process(SOURCE, VELDMARK, message, effects::handle);

      CompletableFuture.allOf(
              CompletableFuture.runAsync(handling), CompletableFuture.runAsync(handling))
          .join();

      assertThat(effects.numbers(VELDMARK, key)).containsExactly(0);
    }
  }

  @Test
  void f03_oneBadMessageInTheMiddleLeavesAloneAndTheOthersKeepTheirOrder() {
    String key = freshKey();
    double before = deadLetters();
    List<Event> events = new ArrayList<>(numbered(key, 500));
    events.set(250, event(key, 250, Integer.MAX_VALUE));

    publish(VELDMARK, events);

    awaitEffects(key, 499);
    assertThat(effects.numbers(VELDMARK, key))
        .containsExactlyElementsOf(upTo(500).stream().filter(number -> number != 250).toList());
    assertThat(deadLetters()).isEqualTo(before + 1);
  }

  @Test
  void f03T05_poisonIsTriedFourTimesThenSetAsideAndTheNextOneIsProcessed() {
    String key = freshKey();
    double before = deadLetters();

    UUID poison =
        publish(VELDMARK, List.of(event(key, 1, Integer.MAX_VALUE), event(key, 2, 0))).getFirst();

    awaitEffects(key, 1);
    assertThat(effects.numbers(VELDMARK, key)).containsExactly(2);
    assertThat(deadLetters()).isEqualTo(before + 1);
    assertThat(effects.tries(poison)).isBetween(4, 5);
  }

  @Test
  void messageThatWorksAtTheThirdTryIsNoDeadLetter() {
    String key = freshKey();
    double before = deadLetters();

    publish(VELDMARK, List.of(event(key, 1, 2), event(key, 2, 0)));

    awaitEffects(key, 2);
    assertThat(effects.numbers(VELDMARK, key)).containsExactly(1, 2);
    assertThat(deadLetters()).isEqualTo(before);
  }

  static Stream<Arguments> wrongTenants() {
    String unknown = UUID.randomUUID().toString();
    String platform = new UUID(0, 0).toString();
    return Stream.of(
        Arguments.of("no tenant", null, freshKey()),
        Arguments.of("no uuid", "veldmark", freshKey()),
        Arguments.of("unknown tenant", unknown, unknown + ":1"),
        Arguments.of("another tenant than the key", OSTREL.toString(), freshKey()),
        Arguments.of("the platform tenant", platform, platform + ":1"));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("wrongTenants")
  void f03T13_recordOfNoTenantIsADeadLetterAndWritesNothing(
      String name, String tenant, String key) {
    double before = deadLetters();
    ConsumerRecord<String, String> record = record(key, 7);
    record.headers().remove(Headers.TENANT_ID);
    if (tenant != null) {
      record.headers().add(Headers.TENANT_ID, tenant.getBytes(StandardCharsets.UTF_8));
    }

    poll(List.of(record));

    assertThat(deadLetters()).isEqualTo(before + 1);
    ConsumerRecord<String, String> letter = letters(key).getLast();
    assertThat(letter.value()).isEqualTo(record.value());
    assertThat(Headers.value(letter, Headers.REASON)).isEqualTo("bad-tenant");
    assertThat(Headers.value(letter, Headers.OFFSET)).isEqualTo("0:7");
    assertThat(rowsOfAllTenants(key)).isZero();
  }

  @Test
  void databaseOutageCostsNoMessageAndNoTry() {
    String key = freshKey();
    double before = deadLetters();
    LocalService.POSTGRES.pause();
    records(key, 0, 50)
        .forEach(
            one ->
                kafka.send(
                    new ProducerRecord<>(one.topic(), 0, one.key(), one.value(), one.headers())));
    await().pollDelay(Duration.ofSeconds(12)).atMost(Duration.ofSeconds(14)).until(() -> true);

    LocalService.POSTGRES.resume();

    awaitEffects(key, 50);
    assertThat(effects.numbers(VELDMARK, key)).containsExactlyElementsOf(upTo(50));
    assertThat(deadLetters()).isEqualTo(before);
  }

  @Test
  void lostConnectionWhileTheDatabaseAnswersIsNoOutage() {
    double before = lettersOf("fault-loser");
    AtomicInteger tries = new AtomicInteger();
    EventConsumer loser =
        new Failing(
            () -> {
              tries.incrementAndGet();
              return new DataAccessResourceFailureException(
                  "an I/O error", new SQLException("the socket was closed", "08006"));
            });
    PollListener listener = listener(loser);
    List<ConsumerRecord<String, String>> one = records(freshKey(), 0, 1);

    for (int time = 0; time < 4; time++) {
      poll(listener, one);
    }

    assertThat(tries).hasValue(4);
    assertThat(lettersOf("fault-loser")).isEqualTo(before + 1);
  }

  @ParameterizedTest
  @MethodSource("hopeless")
  void failureThatNeverHealsIsADeadLetterAtOnce(Throwable failure, int polls) {
    AtomicInteger tries = new AtomicInteger();
    PollListener listener =
        listener(
            new Failing(
                () -> {
                  tries.incrementAndGet();
                  return failure;
                }));
    double before = lettersOf("fault-loser");
    List<ConsumerRecord<String, String>> one = records(freshKey(), 0, 1);

    for (int time = 0; time < polls; time++) {
      assertThat(lettersOf("fault-loser")).isEqualTo(before);
      poll(listener, one);
    }

    assertThat(tries).hasValue(polls);
    assertThat(lettersOf("fault-loser")).isEqualTo(before + 1);
  }

  static Stream<Arguments> hopeless() {
    return Stream.of(
        Arguments.of(refusedWith("23514"), 1),
        Arguments.of(refusedWith("22001"), 1),
        Arguments.of(refusedWith("23503"), 4),
        Arguments.of(new StackOverflowError(), 4));
  }

  private static Throwable refusedWith(String state) {
    return new DataIntegrityViolationException("refused", new SQLException("refused", state));
  }

  @Test
  void refusedRecordBehindAFailingOneIsSetAsideOnlyOnce() {
    double before = lettersOf("fault-loser");
    PollListener listener = listener(new Failing(() -> new IllegalStateException("on purpose")));
    ConsumerRecord<String, String> failing = record(freshKey(), 0);
    ConsumerRecord<String, String> refused = record(freshKey(), 1);
    refused.headers().remove(Headers.TENANT_ID);

    for (int time = 0; time < 4; time++) {
      poll(listener, List.of(failing, refused));
    }

    assertThat(lettersOf("fault-loser")).isEqualTo(before + 2);
  }

  @Test
  void f03_oneAndFiftyRefusedRecordsNeedTheSameRoundTrips() {
    List<ConsumerRecord<String, String>> refused = records(freshKey(), 0, 50);
    refused.forEach(record -> record.headers().remove(Headers.TENANT_ID));
    double before = deadLetters();

    List<String> one = trips.during(() -> poll(refused.subList(0, 1)));
    List<String> many = trips.during(() -> poll(refused));

    assertThat(many).isEqualTo(one).hasSize(1);
    assertThat(deadLetters()).isEqualTo(before + 51);
  }

  @Test
  void recordWaitsWhileItsDeadLetterTopicIsMissing() throws Exception {
    try (Admin admin = LocalService.kafka().admin()) {
      admin.deleteTopics(List.of(DeadLetterTopics.name(Effects.TOPIC, Effects.GROUP))).all().get();
    }
    String key = freshKey();
    ConsumerRecord<String, String> refused = record(key, 7);
    refused.headers().remove(Headers.TENANT_ID);
    double before = deadLetters();
    PollListener listener = listener(effects);
    MockConsumer<String, String> client = client();

    listener.handle(List.of(refused), client, (partition, delay) -> {});
    assertThat(client.position(ONE)).isEqualTo(7);
    assertThat(deadLetters()).isEqualTo(before);

    LocalService.kafka().setUp();
    await()
        .atMost(PATIENCE)
        .until(
            () -> {
              poll(listener, List.of(refused));
              return deadLetters() > before;
            });
    assertThat(letters(key)).isNotEmpty();
  }

  @Test
  void recordTooLargeForItsDeadLetterIsKeptWithoutItsValue() {
    String key = freshKey();
    ConsumerRecord<String, String> small = record(key, 7);
    ConsumerRecord<String, String> large =
        new ConsumerRecord<>(Effects.TOPIC, 0, 7, key, "x".repeat(1_048_570));
    small.headers().forEach(large.headers()::add);
    large.headers().remove(Headers.TENANT_ID);

    poll(List.of(large));

    ConsumerRecord<String, String> letter = letters(key).getFirst();
    assertThat(letter.value()).isNull();
    assertThat(Headers.value(letter, Headers.EMPTIED)).isEqualTo("true");
    assertThat(Headers.value(letter, Headers.REASON)).isEqualTo("bad-tenant");
  }

  private record Failing(Supplier<Throwable> failure) implements EventConsumer {

    @Override
    public String group() {
      return "fault-loser";
    }

    @Override
    public String topic() {
      return Effects.TOPIC;
    }

    @Override
    public void handle(List<Message> messages) {
      Throwable thrown = failure.get();
      if (thrown instanceof Error error) {
        throw error;
      }
      throw (RuntimeException) thrown;
    }
  }

  private double lettersOf(String group) {
    return metrics.counter("faultline.dlt", "topic", Effects.TOPIC, "group", group).count();
  }

  private List<ConsumerRecord<String, String>> letters(String key) {
    TopicPartition only =
        new TopicPartition(DeadLetterTopics.name(Effects.TOPIC, Effects.GROUP), 0);
    try (Consumer<String, String> reader =
        new KafkaConsumer<>(
            LocalService.kafka().loginOf("admin"),
            new StringDeserializer(),
            new StringDeserializer())) {
      reader.assign(List.of(only));
      reader.seekToBeginning(List.of(only));
      long end = reader.endOffsets(List.of(only)).get(only);
      List<ConsumerRecord<String, String>> found = new ArrayList<>();
      while (reader.position(only) < end) {
        reader.poll(Duration.ofSeconds(1)).records(only).stream()
            .filter(letter -> key.equals(letter.key()))
            .forEach(found::add);
      }
      return found;
    }
  }

  private double deadLetters() {
    return lettersOf(Effects.GROUP);
  }

  private PollListener listener(EventConsumer consumer) {
    return new PollListener(consumer, work, new DeadLetterTopics(kafka, metrics));
  }

  private void poll(List<ConsumerRecord<String, String>> records) {
    poll(listener(effects), records);
  }

  private static void poll(PollListener listener, List<ConsumerRecord<String, String>> records) {
    listener.handle(records, client(), (partition, delay) -> {});
  }

  private static MockConsumer<String, String> client() {
    MockConsumer<String, String> client = new MockConsumer<>("earliest");
    client.assign(List.of(ONE));
    client.updateBeginningOffsets(Map.of(ONE, 0L));
    return client;
  }

  private static List<ConsumerRecord<String, String>> records(String key, int from, int to) {
    return IntStream.range(from, to).mapToObj(number -> record(key, number)).toList();
  }

  private static ConsumerRecord<String, String> record(String key, int number) {
    ConsumerRecord<String, String> record =
        new ConsumerRecord<>(
            Effects.TOPIC,
            0,
            number,
            key,
            "{\"number\":%d,\"failures\":0,\"added later\":true}".formatted(number));
    Map<String, String> headers = new LinkedHashMap<>();
    headers.put(Headers.MESSAGE_ID, Uuid7.at(Instant.now()).toString());
    headers.put(Headers.TENANT_ID, VELDMARK.toString());
    headers.put(Headers.TYPE, "probe-noted");
    headers.put(Headers.SCHEMA_VERSION, "1");
    headers.put(Headers.OCCURRED_AT, "2027-01-16T09:00:00Z");
    headers.forEach(
        (name, value) -> record.headers().add(name, value.getBytes(StandardCharsets.UTF_8)));
    return record;
  }
}
