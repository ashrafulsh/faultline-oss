package dev.faultline.intake.adapter.out.kafka;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import dev.faultline.intake.application.IntakeCounts;
import dev.faultline.intake.application.LossReport;
import dev.faultline.intake.domain.RawEvent;
import dev.faultline.platform.telemetry.Traces;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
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
