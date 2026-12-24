package dev.faultline.intake.adapter.out.kafka;

import dev.faultline.intake.application.EventPublisher;
import dev.faultline.intake.application.LossReport;
import dev.faultline.intake.domain.RawEvent;
import dev.faultline.platform.messaging.Headers;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.KafkaException;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

@Component
class KafkaEventPublisher implements EventPublisher {

  static final String TOPIC = "intake.raw-event.v1";

  private static final Logger LOG = LoggerFactory.getLogger(KafkaEventPublisher.class);

  private final KafkaTemplate<String, String> kafka;
  private final JsonMapper json;
  private final LossReport losses;
  private volatile String lastReason = "";

  KafkaEventPublisher(KafkaTemplate<String, String> kafka, JsonMapper json, LossReport losses) {
    this.kafka = kafka;
    this.json = json;
    this.losses = losses;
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
