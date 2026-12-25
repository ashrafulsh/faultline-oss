package dev.faultline.intake.adapter.out.kafka;

import dev.faultline.intake.application.EventPublisher;
import dev.faultline.intake.application.LossReport;
import dev.faultline.intake.domain.RawEvent;
import dev.faultline.platform.messaging.Headers;
import dev.faultline.platform.telemetry.Traces;
import jakarta.annotation.PostConstruct;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.PartitionInfo;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.retry.RetryException;
import org.springframework.core.retry.RetryPolicy;
import org.springframework.core.retry.RetryTemplate;
import org.springframework.kafka.KafkaException;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

@Component
class KafkaEventPublisher implements EventPublisher {

  static final String TOPIC = "intake.raw-event.v1";

  private static final RetryPolicy UNTIL_KAFKA_ANSWERS =
      RetryPolicy.builder().maxRetries(9).delay(Duration.ofMillis(200)).build();
  private static final Logger LOG = LoggerFactory.getLogger(KafkaEventPublisher.class);

  private final KafkaTemplate<String, String> kafka;
  private final JsonMapper json;
  private final LossReport losses;
  private final Traces traces;
  private volatile String lastReason = "";

  KafkaEventPublisher(
      KafkaTemplate<String, String> kafka, JsonMapper json, LossReport losses, Traces traces) {
    this.kafka = kafka;
    this.json = json;
    this.losses = losses;
    this.traces = traces;
  }

  @PostConstruct
  void connect() {
    try {
      new RetryTemplate(UNTIL_KAFKA_ANSWERS).execute(this::partitions);
    } catch (RetryException away) {
      LOG.warn("Kafka does not answer at the start: {}", reason(away));
    }
  }

  private List<PartitionInfo> partitions() {
    try {
      return kafka.partitionsFor(TOPIC);
    } catch (KafkaException | org.apache.kafka.common.KafkaException notYet) {
      kafka.getProducerFactory().reset();
      throw notYet;
    }
  }

  @Override
  public void publish(RawEvent event) {
    try {
      kafka
          .send(record(event))
          .whenComplete(
              (sent, failure) -> {
                if (failure != null) {
                  warn(failure);
                }
              });
    } catch (KafkaException outage) {
      warn(outage);
    }
  }

  private ProducerRecord<String, String> record(RawEvent event) {
    ProducerRecord<String, String> record =
        new ProducerRecord<>(TOPIC, event.tenantId() + ":dev", json.writeValueAsString(event));
    Headers.write(
        record,
        event.messageId(),
        event.tenantId(),
        "raw-event",
        Map.of(Headers.SCHEMA_VERSION, "1", Headers.OCCURRED_AT, event.receivedAt().toString()));
    String trace = traces.ofRawEvent(TOPIC);
    if (trace != null) {
      record.headers().add(Traces.HEADER, trace.getBytes(StandardCharsets.US_ASCII));
    }
    return record;
  }

  @Scheduled(fixedDelay = 1, timeUnit = TimeUnit.SECONDS)
  void reportTheLastLosses() {
    losses.overdue().ifPresent(this::log);
  }

  private void warn(Throwable outage) {
    lastReason = reason(outage);
    losses.lost().ifPresent(this::log);
  }

  private void log(long count) {
    LOG.warn("Kafka is away, {} events were dropped: {}", count, lastReason);
  }

  private static String reason(Throwable outage) {
    Throwable cause = outage.getCause();
    return (cause == null ? outage : cause).toString();
  }
}
