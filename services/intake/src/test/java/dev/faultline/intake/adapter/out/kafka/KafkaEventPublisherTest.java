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

import dev.faultline.intake.application.EventPublisher.Receipt;
import dev.faultline.intake.application.IntakeCounts;
import dev.faultline.intake.application.LossReport;
import dev.faultline.intake.domain.RawEvent;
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

  private KafkaEventPublisher publisher;

  @BeforeEach
  void publisher() {
    publisher =
        new KafkaEventPublisher(
            kafka,
            JsonMapper.shared(),
            new LossReport(Clock.systemUTC()),
            Traces.NONE,
            mock(IntakeCounts.class));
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
    Receipt whole = new Receipt(KafkaEventPublisher.MOST_HELD_BYTES, answered::countDown);
    Receipt one = new Receipt(1, () -> {});

    publisher.start();
    publisher.publish(inform(), whole);
    publisher.publish(inform(), one);
    publisher.publish(inform(), Receipt.NONE);
    verify(kafka, timeout(5_000).times(2))
        .send(ArgumentMatchers.<ProducerRecord<String, String>>any());
    assertThat(answered.getCount()).isEqualTo(1);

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
    publisher.stop();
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
        new SourceSeq(null, 1L),
        1,
        Instant.EPOCH,
        false,
        new Snmp("1.3.6.1.6.3.1.1.5.3", List.of()));
  }

  @Test
  void sendsAgainAfterAStopAndANewStart() {
    given(kafka.send(ArgumentMatchers.<ProducerRecord<String, String>>any()))
        .willReturn(new CompletableFuture<>());
    RawEvent event =
        new RawEvent(
            UUID.randomUUID(),
            UUID.randomUUID(),
            Instant.EPOCH,
            RawEvent.Protocol.SYSLOG_UDP,
            "link down",
            false);

    publisher.start();
    publisher.stop();
    publisher.start();
    publisher.publish(event);
    publisher.stop();

    verify(kafka).send(ArgumentMatchers.<ProducerRecord<String, String>>any());
  }
}
