package dev.faultline.intake.adapter.out.kafka;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockingDetails;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import dev.faultline.intake.application.Accounts;
import dev.faultline.intake.application.EventPublisher.Receipt;
import dev.faultline.intake.application.IntakeCounts;
import dev.faultline.intake.application.LossReport;
import dev.faultline.intake.application.Replayed;
import dev.faultline.intake.application.RunStore;
import dev.faultline.intake.application.SpoolPosition;
import dev.faultline.intake.domain.Loss;
import dev.faultline.intake.domain.Snmp;
import dev.faultline.intake.domain.SourceChannel;
import dev.faultline.intake.domain.SourceEvent;
import dev.faultline.intake.domain.SourceSeq;
import dev.faultline.intake.domain.Trust;
import dev.faultline.platform.telemetry.Traces;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;
import java.util.stream.LongStream;
import org.apache.kafka.common.errors.RecordTooLargeException;
import org.apache.kafka.common.errors.SaslAuthenticationException;
import org.apache.kafka.common.errors.TimeoutException;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.core.ProducerFactory;
import tools.jackson.databind.json.JsonMapper;

class KafkaEventPublisherTest {

  private static final int MUCH = 64 * 1024 * 1024;
  private static final int PLENTY = 100_000;
  private static final UUID NOISY = UUID.randomUUID();

  @TempDir private Path folder;

  private final FakeKafka kafka = new FakeKafka();
  private final KafkaTemplate<String, String> template = kafka.template;
  private final ProducerFactory<String, String> producers = mock();
  private final Accounts accounts = mock(Accounts.class);
  private final RunStore runs = mock();
  private final EventRecords records = new EventRecords(JsonMapper.shared(), Traces.NONE);
  private KafkaEventPublisher publisher;

  @BeforeEach
  void publisher() {
    given(runs.positions("intake-1")).willReturn(Map.of());
    given(template.getProducerFactory()).willReturn(producers);
    doAnswer(
            call -> {
              kafka.close();
              return null;
            })
        .when(producers)
        .reset();
    publisher = publisher(MUCH);
  }

  @AfterEach
  void stop() {
    if (publisher.isRunning()) {
      publisher.stop();
    }
  }

  private KafkaEventPublisher publisher(long mostBytes) {
    return publisher(mostBytes, PLENTY);
  }

  private KafkaEventPublisher publisher(long mostBytes, int perSecond) {
    return publisher(mostBytes, perSecond, perSecond);
  }

  private KafkaEventPublisher publisher(long mostBytes, int perSecond, int vesPerSecond) {
    IntakeCounts counts = mock(IntakeCounts.class);
    SimpleMeterRegistry metrics = new SimpleMeterRegistry();
    return new KafkaEventPublisher(
        template,
        records,
        new Spools(
            template,
            records,
            accounts,
            counts,
            runs,
            metrics,
            "intake-1",
            folder,
            mostBytes,
            perSecond,
            vesPerSecond),
        new LossReport(Clock.systemUTC()),
        counts,
        accounts,
        metrics);
  }

  @Test
  void connectsBeforeTheFirstEventWithANewProducerAfterEachFailure() {
    given(template.partitionsFor(EventRecords.TOPIC))
        .willThrow(new TimeoutException("slow"))
        .willThrow(new SaslAuthenticationException("no login yet"))
        .willReturn(List.of());

    publisher.connect();

    verify(template, times(3)).partitionsFor(EventRecords.TOPIC);
    verify(producers, times(2)).reset();
  }

  @Test
  void startsAlsoWhenKafkaStaysAway() {
    given(template.partitionsFor(EventRecords.TOPIC)).willThrow(new TimeoutException("away"));

    assertThatCode(publisher::connect).doesNotThrowAnyException();

    verify(template, times(10)).partitionsFor(EventRecords.TOPIC);
    verify(template, never()).send(any(), any());
  }

  @Test
  void answersThatWaitTakeNoMoreThanTheirShareOfTheMemory() throws Exception {
    kafka.saysNothing();
    CountDownLatch answered = new CountDownLatch(2);
    CountDownLatch refused = new CountDownLatch(1);
    Receipt whole = new Receipt(KafkaEventPublisher.MOST_HELD_BYTES, answered::countDown, () -> {});

    publisher.start();
    publisher.publish(numbered(1), whole);
    publisher.publish(numbered(2), new Receipt(1, () -> {}, refused::countDown));

    assertThat(refused.await(5, TimeUnit.SECONDS)).isTrue();
    assertThat(answered.getCount()).isEqualTo(2);
    await().atMost(Duration.ofSeconds(10)).until(() -> answered.getCount() == 1);
    publisher.publish(numbered(3), whole);
    assertThat(answered.await(5, TimeUnit.SECONDS)).isTrue();
  }

  @Test
  void eachEventEndsInItsBucketOnce() {
    List<SourceEvent> events = LongStream.range(0, 3).mapToObj(i -> numbered(i)).toList();
    publisher.start();
    publisher.publish(events.get(0), Receipt.NONE);
    await().until(() -> kafka.stored().size() == 1);
    kafka.isAway();
    publisher.publish(events.get(1), Receipt.NONE);
    publisher.stop();
    publisher.publish(events.get(2), Receipt.NONE);

    verify(accounts).published(events.get(0));
    verify(accounts).spooled(events.get(1));
    verify(accounts).dropped(events.get(2), Loss.Reason.QUEUE_FULL);
    verify(accounts, times(1)).published(any());
    verify(accounts, times(1)).spooled(any());
    verify(accounts, times(1)).dropped(any(), any());
    verify(accounts, never()).replayed(any());
  }

  @Test
  void orderIsKeptWhenKafkaGoesAndComesBack() {
    publisher.start();
    publish(0, 50);
    await().until(() -> kafka.stored().size() == 50);
    kafka.isAway();
    publish(50, 100);
    await().untilAsserted(() -> verify(accounts, times(50)).spooled(any()));
    kafka.isBack();
    publish(100, 200);

    await().atMost(Duration.ofSeconds(10)).until(() -> kafka.stored().size() == 200);
    assertThat(numbers()).isSorted().doesNotHaveDuplicates();
    await().atMost(Duration.ofSeconds(5)).untilAsserted(() -> assertThat(replayed()).isNotEmpty());
    publish(200, 201);
    await().untilAsserted(() -> assertThat(kafka.stored()).hasSize(201));
  }

  @Test
  void whatKafkaDoesNotAnswerForTwoSecondsGoesToTheDiskAndIsAnsweredThen() throws Exception {
    kafka.saysNothing();
    CountDownLatch stored = new CountDownLatch(1);
    publisher.start();

    publisher.publish(numbered(7), new Receipt(1, stored::countDown, () -> {}));

    assertThat(stored.await(1, TimeUnit.SECONDS)).isFalse();
    assertThat(stored.await(5, TimeUnit.SECONDS)).isTrue();
    assertThat(Files.readString(folder.resolve(SpoolLane.name(0)), StandardCharsets.ISO_8859_1))
        .contains("\"ticks\":7");
  }

  @Test
  void nothingGoesOutBehindAnEventThatKafkaDidNotTake() {
    kafka.saysNothing();
    publisher.start();
    publish(0, 5);
    await().atMost(Duration.ofSeconds(5)).untilAsserted(() -> verify(producers).reset());
    kafka.isBack();
    publish(5, 8);

    await().atMost(Duration.ofSeconds(10)).until(() -> kafka.stored().size() == 8);
    assertThat(numbers()).containsExactly(0L, 1L, 2L, 3L, 4L, 5L, 6L, 7L);
  }

  @Test
  void anEventThatHoldsNothingIsTakenWhileTheAnswersAreOverTheirLimit() {
    kafka.saysNothing();
    publisher.start();
    publisher.publish(
        numbered(1), new Receipt(KafkaEventPublisher.MOST_HELD_BYTES, () -> {}, () -> {}));
    CountDownLatch hold = new CountDownLatch(1);
    publisher.publish(
        numbered(2),
        new Receipt(
            1,
            () -> {},
            () -> {
              try {
                hold.await();
              } catch (InterruptedException hurried) {
                Thread.currentThread().interrupt();
              }
            }));
    SourceEvent trap = numbered(3);

    publisher.publish(trap, Receipt.NONE);

    verify(accounts, never()).dropped(trap, Loss.Reason.QUEUE_FULL);
    hold.countDown();
  }

  @Test
  void aReplayThatIsRefusedAtOnceLosesTheEventThatIsTooLargeAndGoesOn() {
    kafka.isAway();
    publisher.start();
    publish(0, 3);
    publisher.stop();
    kafka.throwsAtOnce(
        new RecordTooLargeException("large"), value -> value.contains("\"ticks\":1}"));

    publisher = publisher(MUCH);
    publisher.start();

    await().atMost(Duration.ofSeconds(5)).until(() -> published() == 2);
    assertThat(numbers()).containsExactly(0L, 2L);
    assertThat(replayed().getFirst().refused()).hasSize(1);
  }

  @Test
  void aFullSpoolLosesTheNewestAndSaysSo() throws Exception {
    publisher = publisher(1_000);
    kafka.isAway();
    CountDownLatch lost = new CountDownLatch(1);
    publisher.start();

    publisher.publish(numbered(1), Receipt.NONE);
    publisher.publish(numbered(2), Receipt.NONE);
    SourceEvent third = numbered(3);
    publisher.publish(third, new Receipt(1, () -> {}, lost::countDown));

    assertThat(lost.await(5, TimeUnit.SECONDS)).isTrue();
    verify(accounts).dropped(third, Loss.Reason.SPOOL_FULL);
  }

  @Test
  void whatWasLeftInTheSpoolGoesBeforeTheNewEvents() {
    kafka.isAway();
    publisher.start();
    publish(0, 20);
    publisher.stop();
    kafka.isBack();

    publisher = publisher(MUCH);
    publisher.start();
    publish(20, 30);

    await().atMost(Duration.ofSeconds(10)).until(() -> kafka.stored().size() == 30);
    assertThat(numbers()).isSorted();
  }

  @Test
  void aDamagedRecordIsLostAloneAndTheNextIsReplayed() throws IOException {
    kafka.isAway();
    publisher.start();
    publish(0, 3);
    publisher.stop();
    Path file = folder.resolve(SpoolLane.name(0));
    byte[] content = Files.readAllBytes(file);
    content[content.length / 2] ^= 1;
    Files.write(file, content, StandardOpenOption.TRUNCATE_EXISTING);
    kafka.isBack();

    publisher = publisher(MUCH);
    publisher.start();

    await().atMost(Duration.ofSeconds(5)).until(() -> kafka.stored().size() == 2);
    assertThat(numbers()).containsExactly(0L, 2L);
    await().untilAsserted(() -> assertThat(replayed()).hasSize(1));
    assertThat(replayed().getFirst().damaged()).hasSize(1);
  }

  @Test
  void aFailureInsideABatchHoldsBackEverythingBehindIt() {
    kafka.isAway();
    publisher.start();
    publish(0, 10);
    await().untilAsserted(() -> verify(accounts, times(10)).spooled(any()));
    kafka.storesOnly(value -> !value.contains("\"ticks\":4}"));
    await().atMost(Duration.ofSeconds(5)).until(() -> numbers().contains(3L));
    assertThat(published()).isLessThanOrEqualTo(4);

    kafka.isBack();

    await().atMost(Duration.ofSeconds(5)).until(() -> published() == 10);
    assertThat(numbers().stream().distinct()).hasSize(10).isSorted();
  }

  @ParameterizedTest
  @ValueSource(ints = {1, 50})
  void replaySendsAWholeBatchBeforeItWaitsForKafka(int events) {
    kafka.isAway();
    publisher.start();
    publish(0, events);
    publisher.stop();
    kafka.saysNothing();

    publisher = publisher(MUCH);
    publisher.start();

    await().atMost(Duration.ofSeconds(3)).until(() -> kafka.unanswered() == events);
    kafka.isBack();
    await().atMost(Duration.ofSeconds(5)).until(() -> published() == events);
    assertThat(numbers()).hasSize(events).isSorted();
  }

  @Test
  void aReplayThatIsNotAnsweredLetsNothingOutBehindTheFirst() {
    kafka.isAway();
    publisher.start();
    publish(0, 5);
    publisher.stop();
    kafka.saysNothing();

    publisher = publisher(MUCH);
    publisher.start();

    await().atMost(Duration.ofSeconds(8)).untilAsserted(() -> verify(producers).reset());
    kafka.isBack();
    await().atMost(Duration.ofSeconds(8)).until(() -> published() == 5);
    assertThat(numbers()).containsExactly(0L, 1L, 2L, 3L, 4L);
  }

  private long ended(String bucket) {
    return mockingDetails(accounts).getInvocations().stream()
        .filter(call -> call.getMethod().getName().equals(bucket))
        .count();
  }

  private int published() {
    return replayed().stream().mapToInt(one -> one.published().size()).sum();
  }

  @Test
  void anEventThatKafkaCallsTooLargeIsLostAndHoldsUpNothing() {
    kafka.refuses(new RecordTooLargeException("large"), value -> value.contains("\"ticks\":1}"));
    publisher.start();

    publish(0, 3);

    await().until(() -> kafka.stored().size() == 2);
    verify(accounts, times(1)).dropped(any(), any());
    verify(accounts, never()).spooled(any());
  }

  @Test
  void whatKafkaHasNotAnsweredWhenTheServiceStopsWaitsOnTheDisk() {
    kafka.saysNothing();
    publisher.start();
    publish(0, 3);
    await().until(() -> kafka.unanswered() == 3);

    publisher.stop();

    verify(accounts, times(3)).spooled(any());
    kafka.isBack();
    publisher.start();
    await().atMost(Duration.ofSeconds(10)).until(() -> kafka.stored().size() == 3);
    assertThat(numbers()).containsExactly(0L, 1L, 2L);
  }

  @Test
  void sendsAgainAfterAStopAndANewStart() {
    publisher.start();
    publisher.stop();
    publisher.start();
    publish(0, 1);
    publisher.stop();

    assertThat(kafka.stored()).hasSize(1);
  }

  @Test
  void f10T05_whoSendsMoreThanItsShareWaitsOnTheDiskAndDelaysNobody() {
    publisher = publisher(MUCH, 10);
    publisher.start();

    noisy(NOISY, 0, 140);
    publish(500, 505);

    await()
        .atMost(Duration.ofSeconds(1))
        .untilAsserted(() -> assertThat(numbers()).contains(500L, 501L, 502L, 503L, 504L));
    assertThat(numbers()).hasSizeLessThan(145);
    await().atMost(Duration.ofSeconds(10)).until(() -> kafka.stored().size() == 145);
    assertThat(numbers().stream().filter(number -> number < 500))
        .containsExactlyElementsOf(LongStream.range(0, 140).boxed().toList());
    verify(accounts, never()).dropped(any(), any());
  }

  @Test
  void aNoisySourceKeepsItsOrderAlsoWhenKafkaGoesAndComesBack() {
    publisher = publisher(MUCH, 20);
    publisher.start();
    noisy(NOISY, 0, 220);
    await().until(() -> ended("published") + ended("spooled") == 220);
    assertThat(ended("spooled")).isPositive();

    kafka.isAway();
    noisy(NOISY, 220, 230);
    publish(500, 510);
    await().until(() -> ended("published") + ended("spooled") == 240);
    kafka.isBack();
    noisy(NOISY, 230, 240);

    await().atMost(Duration.ofSeconds(15)).until(() -> kafka.stored().size() == 250);
    assertThat(numbers().stream().filter(number -> number < 500))
        .containsExactlyElementsOf(LongStream.range(0, 240).boxed().toList());
  }

  @Test
  void aSenderOfVesHasItsOwnSmallerShare() {
    publisher = publisher(MUCH, 20, 2);
    publisher.start();
    UUID ves = UUID.randomUUID();

    noisy(NOISY, 0, 50);
    LongStream.range(100, 150)
        .forEach(i -> publisher.publish(numbered(ves, i, SourceChannel.VES), Receipt.NONE));
    await().until(() -> ended("published") + ended("spooled") >= 100);

    ArgumentCaptor<SourceEvent> waiting = ArgumentCaptor.captor();
    verify(accounts, atLeast(25)).spooled(waiting.capture());
    assertThat(waiting.getAllValues()).extracting(SourceEvent::sourceId).containsOnly(ves);
  }

  @Test
  void aLaneWaitsUntilKafkaHasAnsweredWhatItsSourceSentBefore() {
    publisher = publisher(MUCH, 20);
    publisher.start();
    kafka.saysNothing();

    noisy(NOISY, 0, 210);
    await()
        .pollInterval(Duration.ofMillis(10))
        .until(() -> ended("spooled") > 0 && kafka.unanswered() + ended("spooled") == 210);
    int sentBefore = kafka.unanswered();

    await()
        .during(Duration.ofMillis(700))
        .atMost(Duration.ofMillis(1_200))
        .until(() -> kafka.unanswered() == sentBefore);
    kafka.isBack();
    await().until(() -> kafka.stored().size() == 210);
    assertThat(numbers()).containsExactlyElementsOf(LongStream.range(0, 210).boxed().toList());
  }

  @Test
  void theLaneOfANoisySourceGoesOnAfterARestartAndIsDeletedWhenItIsStored() {
    publisher = publisher(MUCH, 5);
    publisher.start();
    noisy(NOISY, 0, 70);
    await().until(() -> ended("published") + ended("spooled") == 70);
    assertThat(ended("spooled")).isPositive();
    Path lane = folder.resolve(NOISY.toString());
    assertThat(lane).isDirectory();
    publisher.stop();
    int before = kafka.stored().size();
    assertThat(before).isLessThan(70);

    publisher = publisher(MUCH, 5);
    given(accounts.storedPosition(NOISY.toString()))
        .willAnswer(call -> positionOf(NOISY.toString()));
    publisher.start();

    await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> assertThat(numbers()).contains(69L));
    assertThat(numbers().stream().distinct())
        .containsExactlyElementsOf(LongStream.range(0, 70).boxed().toList());
    await().atMost(Duration.ofSeconds(12)).untilAsserted(() -> assertThat(lane).doesNotExist());
  }

  @Test
  void aLaneThatWasEmptyBeforeTheRestartIsDeletedAfterIt() {
    publisher = publisher(MUCH, 5);
    publisher.start();
    noisy(NOISY, 0, 60);
    await().atMost(Duration.ofSeconds(10)).until(() -> kafka.stored().size() == 60);
    await().until(() -> ended("published") + ended("spooled") == 60);
    publisher.stop();
    Path lane = folder.resolve(NOISY.toString());
    assertThat(lane).isDirectory();

    Map<String, SpoolPosition> stored = Map.of(NOISY.toString(), positionOf(NOISY.toString()));
    given(runs.positions("intake-1")).willReturn(stored);
    publisher = publisher(MUCH, 5);
    publisher.start();

    await().atMost(Duration.ofSeconds(8)).untilAsserted(() -> assertThat(lane).doesNotExist());
    assertThat(kafka.stored()).hasSize(60);
  }

  @Test
  void aLaneThatCannotBeOpenedCostsOnlyTheEventsOfItsSource() throws IOException {
    Files.writeString(folder.resolve(NOISY.toString()), "in the way");
    publisher = publisher(MUCH, 5);
    publisher.start();

    noisy(NOISY, 0, 70);
    publish(500, 505);

    await().untilAsserted(() -> assertThat(numbers()).contains(500L, 501L, 502L, 503L, 504L));
    verify(accounts, atLeast(15)).dropped(any(), eq(Loss.Reason.SPOOL_FULL));
    assertThat(ended("published") + ended("dropped")).isEqualTo(75);
  }

  @Test
  void aProducerThatIsClosedMeanwhileStopsNothing() {
    publisher.start();
    publish(0, 2);
    await().until(() -> kafka.stored().size() == 2);
    kafka.isClosedForOneEvent();
    publish(2, 6);

    await().atMost(Duration.ofSeconds(10)).until(() -> kafka.stored().size() == 6);
    assertThat(numbers()).containsExactly(0L, 1L, 2L, 3L, 4L, 5L);
  }

  @Test
  void theThirtyThirdNoisySourceLosesWhatIsAboveItsShare() {
    publisher = publisher(MUCH, 1);
    publisher.start();

    IntStream.range(0, Spools.MOST_LANES + 1).forEach(i -> noisy(UUID.randomUUID(), 0, 40));

    await()
        .atMost(Duration.ofSeconds(5))
        .untilAsserted(
            () -> {
              ArgumentCaptor<SourceEvent> lost = ArgumentCaptor.captor();
              verify(accounts, atLeast(29)).dropped(lost.capture(), any());
              assertThat(lost.getAllValues().stream().map(SourceEvent::sourceId).distinct())
                  .hasSize(1);
            });
    verify(accounts, never()).dropped(any(), eq(Loss.Reason.SPOOL_FULL));
  }

  @Test
  void noisySourcesLeaveHalfOfTheDiskToAnOutage() {
    publisher = publisher(20_000, 1);
    publisher.start();

    noisy(NOISY, 0, 100);
    await()
        .atMost(Duration.ofSeconds(5))
        .untilAsserted(
            () -> verify(accounts, atLeast(1)).dropped(any(), eq(Loss.Reason.SPOOL_FULL)));
    kafka.isAway();
    SourceEvent other = numbered(1);
    publisher.publish(other, Receipt.NONE);

    await().untilAsserted(() -> verify(accounts).spooled(other));
  }

  private @Nullable SpoolPosition positionOf(String lane) {
    return replayed().stream()
        .filter(one -> one.lane().equals(lane))
        .map(Replayed::position)
        .reduce((older, newer) -> newer)
        .orElse(null);
  }

  private void noisy(UUID source, int from, int to) {
    LongStream.range(from, to).forEach(i -> publisher.publish(numbered(source, i), Receipt.NONE));
  }

  private void publish(int from, int to) {
    LongStream.range(from, to).forEach(i -> publisher.publish(numbered(i), Receipt.NONE));
  }

  private List<Long> numbers() {
    return kafka.stored().stream()
        .map(value -> JsonMapper.shared().readTree(value).get("sourceSeq").get("ticks").asLong())
        .toList();
  }

  private List<Replayed> replayed() {
    ArgumentCaptor<Replayed> all = ArgumentCaptor.captor();
    verify(accounts, atLeast(0)).replayed(all.capture());
    return all.getAllValues();
  }

  static SourceEvent numbered(long number) {
    return numbered(UUID.randomUUID(), number);
  }

  private static SourceEvent numbered(UUID source, long number) {
    return numbered(source, number, SourceChannel.SNMP_INFORM);
  }

  private static SourceEvent numbered(UUID source, long number, SourceChannel channel) {
    return new SourceEvent(
        UUID.randomUUID(),
        UUID.randomUUID(),
        source,
        null,
        Trust.HIGH,
        channel,
        Instant.EPOCH,
        null,
        new SourceSeq(null, number, null, null),
        1,
        Instant.EPOCH,
        false,
        new Snmp("1.3.6.1.6.3.1.1.5.3", List.of()),
        null,
        null,
        null);
  }
}
