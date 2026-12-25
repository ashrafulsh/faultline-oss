package dev.faultline.platform.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import dev.faultline.platform.Uuid7;
import dev.faultline.platform.tenancy.Tenant;
import dev.faultline.platformtest.LocalService;
import dev.faultline.platformtest.TestIdentity;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.stream.IntStream;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentMatchers;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureRestTestClient;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.http.MediaType;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.web.servlet.client.EntityExchangeResult;
import org.springframework.test.web.servlet.client.RestTestClient;
import org.springframework.web.ErrorResponseException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@AutoConfigureRestTestClient
class ReplayIT extends MessagingTest {

  private static final String LETTERS = DeadLetterTopics.name(Effects.TOPIC, Effects.GROUP);
  private static final Instant FUTURE = Instant.parse("2100-01-01T00:00:00Z");
  private static final JsonMapper JSON = JsonMapper.shared();

  @Autowired private RestTestClient client;
  @Autowired private KafkaTemplate<String, String> kafka;
  @Autowired private ConsumerFactory<String, String> readers;

  @Test
  void f03_replayedLetterIsHandledOnceWithTheSameIdAndTenant() {
    Instant from = moment();
    String key = freshKey();
    UUID failed = publish(VELDMARK, List.of(event(key, 1, 4))).getFirst();
    await().atMost(PATIENCE).until(() -> recordsOf(LETTERS, key).size() == 1);
    publish(VELDMARK, List.of(event(key, 2, 0)));
    awaitEffects(key, 1);
    assertThat(effects.numbers(VELDMARK, key)).containsExactly(2);

    JsonNode first = replayed(wish(from, 1_000));
    awaitEffects(key, 2);
    JsonNode second = replayed(wish(from, 1_000));
    assertThat(
            effects.inTenant(
                Tenant.PLATFORM,
                () ->
                    database
                        .sql(
                            """
                            select count(*) from audit_event
                             where action = 'dead-letters.replay-asked' and object_id = ?
                               and (after ->> 'from')::timestamptz = ?
                            """)
                        .params(LETTERS, Timestamp.from(from))
                        .query(Long.class)
                        .single()))
        .isEqualTo(2);

    assertThat(first.get("replayed").asInt()).isEqualTo(1);
    assertThat(second.get("replayed").asInt()).isEqualTo(1);
    List<ConsumerRecord<String, String>> sent = recordsOf(Effects.TOPIC, key);
    assertThat(sent).hasSize(4);
    assertThat(sent.stream().filter(one -> failed.toString().equals(id(one))).toList())
        .hasSize(3)
        .allSatisfy(
            one -> {
              assertThat(Headers.value(one, Headers.TENANT_ID)).isEqualTo(VELDMARK.toString());
              assertThat(one.value()).isEqualTo(sent.getFirst().value());
              assertThat(Headers.value(one, Headers.REASON)).isNull();
              assertThat(Headers.value(one, Headers.OFFSET)).isNull();
            });
    String marker = freshKey();
    publish(VELDMARK, List.of(event(marker, 9, 0)));
    awaitEffects(marker, 1);
    assertThat(effects.numbers(VELDMARK, key)).containsExactly(2, 1);
  }

  @Test
  void f03_limitEndsAReplayAndTheAnswerSaysWhereToGoOn() {
    Instant from = moment();
    String key = freshKey();
    IntStream.range(0, 5).forEach(number -> letter(key, VELDMARK, number));

    JsonNode part = replayed(wish(from, 3));
    JsonNode rest = replayed(wish(Instant.parse(part.get("next").asString()), 1_000));

    assertThat(part.get("replayed").asInt()).isEqualTo(3);
    assertThat(rest.get("replayed").asInt()).isEqualTo(2);
    assertThat(rest.get("next").isNull()).isTrue();
    awaitEffects(key, 5);
    assertThat(effects.numbers(VELDMARK, key)).containsExactly(0, 1, 2, 3, 4);
  }

  @Test
  void lettersOfOneMillisecondStayTogetherSoTheNextRequestGoesOn() {
    Instant from = moment();
    String key = freshKey();
    long same = moment().toEpochMilli();
    IntStream.range(0, 5).forEach(number -> letter(key, VELDMARK, number, Instant.now(), same));
    letter(key, VELDMARK, 5, Instant.now(), same + 1);

    JsonNode part = replayed(wish(from, 2));
    JsonNode rest = replayed(wish(Instant.parse(part.get("next").asString()), 2));

    assertThat(part.get("replayed").asInt()).isEqualTo(5);
    assertThat(rest.get("replayed").asInt()).isEqualTo(1);
    assertThat(rest.get("next").isNull()).isTrue();
  }

  @Test
  void letterFromASlowerClockIsFoundBehindALaterOne() {
    Instant from = moment();
    String key = freshKey();
    letter(key, VELDMARK, 1, Instant.now(), from.toEpochMilli() + 300);
    letter(key, VELDMARK, 2, Instant.now(), from.toEpochMilli() + 100);
    Map<String, Object> wish = wish(from, 10);
    wish.put("to", from.plusMillis(200));

    JsonNode result = replayed(wish);
    await().until(() -> moment().isAfter(from.plusMillis(301)));

    assertThat(result.get("replayed").asInt()).isEqualTo(1);
    assertThat(recordsOf(Effects.TOPIC, key)).hasSize(1);
  }

  @Test
  void messageThatReadersMayHaveForgottenIsNotSentAgain() {
    Instant from = moment();
    String key = freshKey();
    letter(key, VELDMARK, 1, Instant.now().minus(Duration.ofDays(8)), null);

    JsonNode result = replayed(wish(from, 10));

    assertThat(result.get("skipped").asInt()).isEqualTo(1);
    assertThat(recordsOf(Effects.TOPIC, key)).isEmpty();
  }

  @Test
  void onlyLettersOfTheAskedTimeAndOperatorAreSent() {
    String early = freshKey();
    letter(early, VELDMARK, 1);
    Instant from = moment();
    String wanted = freshKey();
    String foreign = OSTREL + ":" + UUID.randomUUID();
    letter(wanted, VELDMARK, 2);
    letter(foreign, OSTREL, 3);
    Instant to = moment();
    String late = freshKey();
    letter(late, VELDMARK, 4);

    Map<String, Object> wish = wish(from, 1_000);
    wish.put("to", to);
    wish.put("tenantId", VELDMARK);
    JsonNode result = replayed(wish);

    assertThat(result.get("replayed").asInt()).isEqualTo(1);
    assertThat(result.get("next").isNull()).isTrue();
    assertThat(recordsOf(Effects.TOPIC, wanted)).hasSize(1);
    assertThat(recordsOf(Effects.TOPIC, foreign)).isEmpty();
    assertThat(recordsOf(Effects.TOPIC, early)).isEmpty();
    assertThat(recordsOf(Effects.TOPIC, late)).isEmpty();
  }

  @Test
  void letterWithoutAnOperatorIsSkippedAndCounted() {
    Instant from = moment();
    String key = freshKey();
    kafka.send(LETTERS, key, "{}").join();
    letter(key, VELDMARK, 5);

    JsonNode result = replayed(wish(from, 1_000));

    assertThat(result.get("skipped").asInt()).isEqualTo(1);
    assertThat(result.get("replayed").asInt()).isEqualTo(1);
  }

  @ParameterizedTest
  @CsvSource({
    "topic, fault.probe-noted.v1, 400, validation",
    "topic, intake.raw-event.v1.dlt.fault-normaliser, 400, validation",
    "topic, fault.probe-noted.v1.dlt.fault-recorder/../x, 400, validation",
    "topic, fault.probe-noted.v1.dlt.fault-nobody, 404, topic-unknown",
    "topic, fault.probe-state.v1.dlt.fault-loser, 409, state-topic",
    "topic, , 400, validation",
    "from, 2099-01-01T00:00:00Z, 400, validation",
    "from, 1969-01-01T00:00:00Z, 400, validation",
    "from, yesterday, 400, validation",
    "from, , 400, validation",
    "to, 2020-01-01T00:00:00Z, 400, validation",
    "to, , 400, validation",
    "limit, 0, 400, validation",
    "limit, 1001, 400, validation",
    "limit, , 400, validation",
    "tenantId, veldmark, 400, validation"
  })
  void wrongWishIsRefusedAndSaysWhy(String field, @Nullable String value, int status, String code) {
    Map<String, Object> wish = wish(Instant.parse("2026-01-01T00:00:00Z"), 10);
    wish.put(field, value);

    EntityExchangeResult<byte[]> answer = ask(wish);

    assertThat(answer.getStatus().value()).isEqualTo(status);
    assertThat(body(answer).get("code").asString()).isEqualTo(code);
  }

  @Test
  void brokerThatIsAwayGivesAClearAnswer() {
    LocalService.KAFKA.pause();

    EntityExchangeResult<byte[]> answer = ask(wish(Instant.parse("2026-01-01T00:00:00Z"), 10));

    assertThat(answer.getStatus().value()).isEqualTo(503);
    assertThat(body(answer).get("code").asString()).isEqualTo("broker-unavailable");
  }

  @Test
  void letterThatKafkaDoesNotTakeIsNotReportedAsSent() {
    Instant from = moment();
    letter(freshKey(), VELDMARK, 1);
    KafkaTemplate<String, String> refusing = mock();
    when(refusing.send(ArgumentMatchers.<ProducerRecord<String, String>>any()))
        .thenReturn(CompletableFuture.failedFuture(new IllegalStateException("on purpose")));
    DeadLetterReplay replay =
        new DeadLetterReplay("fault", readers, refusing, Clock.systemUTC(), () -> null);

    assertThatThrownBy(
            () -> replay.replay(new DeadLetterReplay.Wish(LETTERS, from, FUTURE, 10, null)))
        .isInstanceOfSatisfying(
            ErrorResponseException.class,
            refusal -> assertThat(refusal.getStatusCode().value()).isEqualTo(503));
  }

  private JsonNode replayed(Map<String, Object> wish) {
    EntityExchangeResult<byte[]> answer = ask(wish);
    assertThat(answer.getStatus().value()).isEqualTo(200);
    return body(answer);
  }

  private EntityExchangeResult<byte[]> ask(Map<String, Object> wish) {
    return client
        .post()
        .uri("/internal/v1/dead-letters/replay")
        .headers(headers -> headers.setBearerAuth(TestIdentity.shared().inside("platform_admin")))
        .contentType(MediaType.APPLICATION_JSON)
        .body(wish)
        .exchange()
        .expectBody()
        .returnResult();
  }

  private static JsonNode body(EntityExchangeResult<byte[]> answer) {
    return JSON.readTree(answer.getResponseBody());
  }

  private static Map<String, Object> wish(Instant from, int limit) {
    return new HashMap<>(Map.of("topic", LETTERS, "from", from, "to", FUTURE, "limit", limit));
  }

  private void letter(String key, UUID tenant, int number) {
    letter(key, tenant, number, Instant.now(), null);
    moment();
  }

  private void letter(
      String key, UUID tenant, int number, Instant created, @Nullable Long setAside) {
    ProducerRecord<String, String> letter =
        new ProducerRecord<>(
            LETTERS, 0, setAside, key, "{\"number\":%d,\"failures\":0}".formatted(number));
    Headers.write(
        letter,
        Uuid7.at(created),
        tenant,
        "probe-noted",
        Map.of(Headers.SCHEMA_VERSION, "1", Headers.OCCURRED_AT, "2027-01-16T09:00:00Z"));
    letter.headers().add(Headers.REASON, "IllegalStateException".getBytes(StandardCharsets.UTF_8));
    kafka.send(letter).join();
  }

  private static Instant moment() {
    try {
      Thread.sleep(5);
    } catch (InterruptedException stopped) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(stopped);
    }
    return Instant.ofEpochMilli(System.currentTimeMillis());
  }

  private static @Nullable String id(ConsumerRecord<String, String> record) {
    return Headers.value(record, Headers.MESSAGE_ID);
  }

  static List<ConsumerRecord<String, String>> recordsOf(String topic, String key) {
    try (Consumer<String, String> reader =
        new KafkaConsumer<>(
            LocalService.kafka().loginOf("admin"),
            new StringDeserializer(),
            new StringDeserializer())) {
      List<TopicPartition> all =
          reader.partitionsFor(topic).stream()
              .map(part -> new TopicPartition(topic, part.partition()))
              .toList();
      reader.assign(all);
      reader.seekToBeginning(all);
      Map<TopicPartition, Long> ends = reader.endOffsets(all);
      List<ConsumerRecord<String, String>> found = new ArrayList<>();
      while (all.stream().anyMatch(part -> reader.position(part) < ends.get(part))) {
        reader
            .poll(Duration.ofSeconds(1))
            .forEach(
                one -> {
                  if (key.equals(one.key())) {
                    found.add(one);
                  }
                });
      }
      return found;
    }
  }
}
