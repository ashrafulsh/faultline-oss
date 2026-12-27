package dev.faultline.intake.adapter.out.kafka;

import dev.faultline.intake.application.EventPublisher;
import dev.faultline.intake.application.IntakeCounts;
import dev.faultline.intake.application.LossReport;
import dev.faultline.intake.domain.RawEvent;
import dev.faultline.intake.domain.SourceEvent;
import dev.faultline.platform.messaging.Headers;
import dev.faultline.platform.telemetry.Traces;
import jakarta.annotation.PostConstruct;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.PartitionInfo;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;
import org.springframework.core.retry.RetryException;
import org.springframework.core.retry.RetryPolicy;
import org.springframework.core.retry.RetryTemplate;
import org.springframework.kafka.KafkaException;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

@Component
class KafkaEventPublisher implements EventPublisher, SmartLifecycle {

  static final String TOPIC = "intake.raw-event.v1";
  static final String SOURCE_EVENTS = "intake.raw-event.v2";

  private static final int BEFORE_THE_LISTENERS = DEFAULT_PHASE - 1;
  private static final Duration LONGEST_GOODBYE = Duration.ofSeconds(10);

  private static final RetryPolicy UNTIL_KAFKA_ANSWERS =
      RetryPolicy.builder().maxRetries(9).delay(Duration.ofMillis(200)).build();
  private static final Logger LOG = LoggerFactory.getLogger(KafkaEventPublisher.class);

  private final KafkaTemplate<String, String> kafka;
  private final JsonMapper json;
  private final LossReport losses;
  private final Traces traces;
  private final IntakeCounts counts;
  private final WaitingRoom<ProducerRecord<String, String>> waiting = new WaitingRoom<>();
  private volatile @Nullable Thread sender;
  private volatile String lastReason = "";

  KafkaEventPublisher(
      KafkaTemplate<String, String> kafka,
      JsonMapper json,
      LossReport losses,
      Traces traces,
      IntakeCounts counts) {
    this.kafka = kafka;
    this.json = json;
    this.losses = losses;
    this.traces = traces;
    this.counts = counts;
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
  public void start() {
    waiting.open();
    sender = Thread.ofPlatform().name("raw-events").start(this::send);
  }

  @Override
  public void stop() {
    Thread running = sender;
    sender = null;
    waiting.close();
    try {
      if (running != null && !running.join(LONGEST_GOODBYE)) {
        LOG.warn("{} events were not sent before the end", waiting.size());
      }
    } catch (InterruptedException hurried) {
      Thread.currentThread().interrupt();
    }
  }

  @Override
  public boolean isRunning() {
    return sender != null;
  }

  @Override
  public int getPhase() {
    return BEFORE_THE_LISTENERS;
  }

  @Override
  public void publish(RawEvent event) {
    counts.received(event.protocol().name());
    offer(
        TOPIC,
        "1",
        event.tenantId() + ":dev",
        event.messageId(),
        event.tenantId(),
        event.receivedAt(),
        json.writeValueAsString(event));
  }

  @Override
  public void publish(SourceEvent event) {
    offer(
        SOURCE_EVENTS,
        "2",
        event.tenantId() + ":" + event.sourceId(),
        event.messageId(),
        event.tenantId(),
        event.receivedAt(),
        json.writeValueAsString(event));
  }

  private void offer(
      String topic,
      String version,
      String key,
      UUID message,
      UUID tenant,
      Instant receivedAt,
      String content) {
    ProducerRecord<String, String> record = new ProducerRecord<>(topic, key, content);
    Headers.write(
        record,
        message,
        tenant,
        "raw-event",
        Map.of(Headers.SCHEMA_VERSION, version, Headers.OCCURRED_AT, receivedAt.toString()));
    String trace = traces.ofRawEvent(topic);
    if (trace != null) {
      record.headers().add(Traces.HEADER, trace.getBytes(StandardCharsets.US_ASCII));
    }
    if (!waiting.offer(record, content.getBytes(StandardCharsets.UTF_8).length)) {
      lost("64 MiB of events wait already");
    }
  }

  private void send() {
    for (var next = waiting.next(); next != null; next = waiting.next()) {
      handOver(next);
    }
  }

  private void handOver(ProducerRecord<String, String> record) {
    try {
      kafka
          .send(record)
          .whenComplete(
              (sent, failure) -> {
                if (failure != null) {
                  lost(reason(failure));
                }
              });
    } catch (KafkaException outage) {
      lost(reason(outage));
    }
  }

  @Scheduled(fixedDelay = 1, timeUnit = TimeUnit.SECONDS)
  void reportTheLastLosses() {
    losses.overdue().ifPresent(this::log);
  }

  private void lost(String reason) {
    lastReason = reason;
    counts.lost();
    losses.lost().ifPresent(this::log);
  }

  private void log(long count) {
    LOG.warn("{} events were dropped: {}", count, lastReason);
  }

  private static String reason(Throwable outage) {
    Throwable cause = outage.getCause();
    return (cause == null ? outage : cause).toString();
  }
}
