package dev.faultline.intake.adapter.out.kafka;

import com.fasterxml.jackson.annotation.JsonInclude;
import dev.faultline.intake.application.Accounts;
import dev.faultline.intake.application.EventPublisher;
import dev.faultline.intake.application.IntakeCounts;
import dev.faultline.intake.application.LossReport;
import dev.faultline.intake.domain.SourceEvent;
import dev.faultline.intake.domain.SourceSeq;
import dev.faultline.platform.messaging.Headers;
import dev.faultline.platform.telemetry.Traces;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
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

  static final String TOPIC = "intake.raw-event.v3";
  static final long MOST_HELD_BYTES = 32L * 1024 * 1024;

  private static final int BEFORE_THE_ARRIVALS = DEFAULT_PHASE - 2;
  private static final Duration LONGEST_GOODBYE = Duration.ofSeconds(10);

  private record Waiting(
      ProducerRecord<String, String> record, SourceEvent event, Receipt receipt) {}

  private interface LeftOutWhenEmpty {
    @JsonInclude(JsonInclude.Include.NON_NULL)
    Long sequence();

    @JsonInclude(JsonInclude.Include.NON_NULL)
    String eventId();
  }

  private static final RetryPolicy UNTIL_KAFKA_ANSWERS =
      RetryPolicy.builder().maxRetries(9).delay(Duration.ofMillis(200)).build();
  private static final Logger LOG = LoggerFactory.getLogger(KafkaEventPublisher.class);

  private final KafkaTemplate<String, String> kafka;
  private final JsonMapper json;
  private final LossReport losses;
  private final Traces traces;
  private final IntakeCounts counts;
  private final Accounts accounts;
  private final WaitingRoom<Waiting> waiting = new WaitingRoom<>();
  private final AtomicLong held = new AtomicLong();
  private final ExecutorService receipts =
      Executors.newSingleThreadExecutor(Thread.ofPlatform().daemon().name("receipts").factory());
  private volatile @Nullable Thread sender;
  private volatile String lastReason = "";

  KafkaEventPublisher(
      KafkaTemplate<String, String> kafka,
      JsonMapper json,
      LossReport losses,
      Traces traces,
      IntakeCounts counts,
      Accounts accounts) {
    this.kafka = kafka;
    this.json = json.rebuild().addMixIn(SourceSeq.class, LeftOutWhenEmpty.class).build();
    this.losses = losses;
    this.traces = traces;
    this.counts = counts;
    this.accounts = accounts;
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
    return BEFORE_THE_ARRIVALS;
  }

  @Override
  public void publish(SourceEvent event, Receipt receipt) {
    String content = json.writeValueAsString(event);
    ProducerRecord<String, String> record =
        new ProducerRecord<>(TOPIC, event.tenantId() + ":" + event.sourceId(), content);
    Headers.write(
        record,
        event.messageId(),
        event.tenantId(),
        "raw-event",
        Map.of(Headers.SCHEMA_VERSION, "3", Headers.OCCURRED_AT, event.receivedAt().toString()));
    String trace = traces.ofRawEvent(TOPIC);
    if (trace != null) {
      record.headers().add(Traces.HEADER, trace.getBytes(StandardCharsets.US_ASCII));
    }
    if (held.addAndGet(receipt.heldBytes()) > MOST_HELD_BYTES) {
      lost(event, receipt, "too many events wait for an answer already");
    } else if (!waiting.offer(
        new Waiting(record, event, receipt), content.getBytes(StandardCharsets.UTF_8).length)) {
      lost(event, receipt, "64 MiB of events wait already");
    }
  }

  private void send() {
    for (var next = waiting.next(); next != null; next = waiting.next()) {
      handOver(next);
    }
    kafka.flush();
  }

  private void handOver(Waiting next) {
    try {
      kafka
          .send(next.record())
          .whenComplete(
              (sent, failure) -> {
                if (failure == null) {
                  accounts.published(next.event());
                  end(next.receipt(), next.receipt().whenStored());
                } else {
                  lost(next.event(), next.receipt(), reason(failure));
                }
              });
    } catch (KafkaException outage) {
      lost(next.event(), next.receipt(), reason(outage));
    }
  }

  private void end(Receipt receipt, Runnable answer) {
    if (receipt == Receipt.NONE) {
      return;
    }
    receipts.execute(
        () -> {
          try {
            answer.run();
          } finally {
            held.addAndGet(-receipt.heldBytes());
          }
        });
  }

  @PreDestroy
  void end() {
    receipts.shutdown();
  }

  @Scheduled(fixedDelay = 1, timeUnit = TimeUnit.SECONDS)
  void reportTheLastLosses() {
    losses.overdue().ifPresent(this::log);
  }

  private void lost(SourceEvent event, Receipt receipt, String reason) {
    accounts.dropped(event);
    end(receipt, receipt.whenLost());
    lastReason = reason;
    counts.lost(event.repeatCount());
    losses.lost(event.repeatCount()).ifPresent(this::log);
  }

  private void log(long count) {
    LOG.warn("{} events were dropped: {}", count, lastReason);
  }

  private static String reason(Throwable outage) {
    Throwable cause = outage.getCause();
    return (cause == null ? outage : cause).toString();
  }
}
