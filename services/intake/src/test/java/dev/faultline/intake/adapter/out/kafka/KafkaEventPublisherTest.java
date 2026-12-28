package dev.faultline.intake.adapter.out.kafka;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;

import dev.faultline.intake.application.Accounts;
import dev.faultline.intake.application.EventPublisher.Receipt;
import dev.faultline.intake.application.IntakeCounts;
import dev.faultline.intake.application.LossReport;
import dev.faultline.intake.domain.Snmp;
import dev.faultline.intake.domain.SourceChannel;
import dev.faultline.intake.domain.SourceEvent;
import dev.faultline.intake.domain.SourceSeq;
import dev.faultline.intake.domain.Trust;
import dev.faultline.platform.telemetry.Traces;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.errors.SaslAuthenticationException;
import org.apache.kafka.common.errors.TimeoutException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentMatchers;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.core.ProducerFactory;
import org.springframework.kafka.support.SendResult;
import tools.jackson.databind.json.JsonMapper;

@ExtendWith(MockitoExtension.class)
class KafkaEventPublisherTest {

  @Mock private KafkaTemplate<String, String> kafka;
  @Mock private ProducerFactory<String, String> producers;

  private final Accounts accounts = mock(Accounts.class);
  private KafkaEventPublisher publisher;

  @BeforeEach
  void publisher() {
    publisher =
        new KafkaEventPublisher(
            kafka,
            JsonMapper.shared(),
            new LossReport(Clock.systemUTC()),
            Traces.NONE,
            mock(IntakeCounts.class),
            accounts);
  }

  @Test
  void connectsBeforeTheFirstEventWithANewProducerAfterEachFailure() {
    given(kafka.getProducerFactory()).willReturn(producers);
    given(kafka.partitionsFor(KafkaEventPublisher.TOPIC))
        .willThrow(new TimeoutException("slow"))
        .willThrow(new SaslAuthenticationException("no login yet"))
        .willReturn(List.of());

    publisher.connect();

    verify(kafka, times(3)).partitionsFor(KafkaEventPublisher.TOPIC);
    verify(producers, times(2)).reset();
  }

  @Test
  void startsAlsoWhenKafkaStaysAway() {
    given(kafka.getProducerFactory()).willReturn(producers);
    given(kafka.partitionsFor(KafkaEventPublisher.TOPIC)).willThrow(new TimeoutException("away"));

    assertThatCode(publisher::connect).doesNotThrowAnyException();

    verify(kafka, times(10)).partitionsFor(KafkaEventPublisher.TOPIC);
    verify(kafka, never()).send(any(), any());
  }

  @Test
  void answersThatWaitTakeNoMoreThanTheirShareOfTheMemory() throws Exception {
    CompletableFuture<SendResult<String, String>> kafkaAnswers = new CompletableFuture<>();
    given(kafka.send(ArgumentMatchers.<ProducerRecord<String, String>>any()))
        .willReturn(kafkaAnswers)
        .willReturn(new CompletableFuture<>())
        .willReturn(CompletableFuture.failedFuture(new TimeoutException("away")));
    CountDownLatch answered = new CountDownLatch(1);
    CountDownLatch lost = new CountDownLatch(1);
    CountDownLatch refused = new CountDownLatch(1);
    Receipt whole =
        new Receipt(KafkaEventPublisher.MOST_HELD_BYTES, answered::countDown, lost::countDown);
    Receipt one = new Receipt(1, () -> {}, refused::countDown);

    publisher.start();
    publisher.publish(inform(), whole);
    publisher.publish(inform(), one);
    publisher.publish(inform(), Receipt.NONE);
    verify(kafka, timeout(5_000).times(2))
        .send(ArgumentMatchers.<ProducerRecord<String, String>>any());
    assertThat(answered.getCount()).isEqualTo(1);
    assertThat(refused.await(5, TimeUnit.SECONDS)).isTrue();

    kafkaAnswers.complete(null);
    assertThat(answered.await(5, TimeUnit.SECONDS)).isTrue();
    await()
        .atMost(Duration.ofSeconds(5))
        .untilAsserted(
            () -> {
              publisher.publish(inform(), whole);
              verify(kafka, atLeast(4))
                  .send(ArgumentMatchers.<ProducerRecord<String, String>>any());
            });
    assertThat(lost.await(5, TimeUnit.SECONDS)).isTrue();
    publisher.stop();
  }

  @Test
  void eachEventEndsInItsBucketOnce() {
    given(kafka.send(ArgumentMatchers.<ProducerRecord<String, String>>any()))
        .willReturn(CompletableFuture.completedFuture(null))
        .willReturn(CompletableFuture.failedFuture(new TimeoutException("away")))
        .willThrow(new org.springframework.kafka.KafkaException("no metadata"));
    List<SourceEvent> events = List.of(inform(), inform(), inform(), inform());

    publisher.start();
    events.subList(0, 3).forEach(event -> publisher.publish(event, Receipt.NONE));
    publisher.stop();
    publisher.publish(events.get(3), Receipt.NONE);

    verify(accounts).published(events.get(0));
    verify(accounts).dropped(events.get(1));
    verify(accounts).dropped(events.get(2));
    verify(accounts).dropped(events.get(3));
    verifyNoMoreInteractions(accounts);
    verify(kafka).flush();
  }

  private static SourceEvent inform() {
    return new SourceEvent(
        UUID.randomUUID(),
        UUID.randomUUID(),
        UUID.randomUUID(),
        null,
        Trust.HIGH,
        SourceChannel.SNMP_INFORM,
        Instant.EPOCH,
        null,
        new SourceSeq(null, 1L, null, null),
        1,
        Instant.EPOCH,
        false,
        new Snmp("1.3.6.1.6.3.1.1.5.3", List.of()),
        null,
        null);
  }

  @Test
  void sendsAgainAfterAStopAndANewStart() {
    given(kafka.send(ArgumentMatchers.<ProducerRecord<String, String>>any()))
        .willReturn(new CompletableFuture<>());

    publisher.start();
    publisher.stop();
    publisher.start();
    publisher.publish(inform(), Receipt.NONE);
    publisher.stop();

    verify(kafka).send(ArgumentMatchers.<ProducerRecord<String, String>>any());
  }
}
