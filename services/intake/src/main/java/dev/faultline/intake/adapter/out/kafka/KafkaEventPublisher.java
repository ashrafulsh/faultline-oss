package dev.faultline.intake.adapter.out.kafka;

import dev.faultline.intake.application.Accounts;
import dev.faultline.intake.application.EventPublisher;
import dev.faultline.intake.application.IntakeCounts;
import dev.faultline.intake.application.LossReport;
import dev.faultline.intake.domain.Loss;
import dev.faultline.intake.domain.SourceEvent;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.LockSupport;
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

@Component
class KafkaEventPublisher implements EventPublisher, SmartLifecycle {

  static final long MOST_HELD_BYTES = 32L * 1024 * 1024;

  private static final int BEFORE_THE_ARRIVALS = DEFAULT_PHASE - 2;
  private static final Duration LONGEST_GOODBYE = Duration.ofSeconds(10);
  private static final long LOOK_MILLIS = 200;
  private static final long LONGEST_ANSWER = TimeUnit.SECONDS.toNanos(2);
  private static final long LONGEST_UNSYNCED = TimeUnit.MILLISECONDS.toNanos(200);
  private static final long LONGEST_CATCH_UP = TimeUnit.SECONDS.toNanos(2);
  private static final long CATCH_UP_LOOK_MILLIS = 5;

  private record Waiting(
      ProducerRecord<String, String> record, SourceEvent event, Receipt receipt) {}

  private record Flight(Waiting waiting, CompletableFuture<Boolean> stored, long since) {}

  private static final RetryPolicy UNTIL_KAFKA_ANSWERS =
      RetryPolicy.builder().maxRetries(9).delay(Duration.ofMillis(200)).build();
  private static final Logger LOG = LoggerFactory.getLogger(KafkaEventPublisher.class);

  private final KafkaTemplate<String, String> kafka;
  private final EventRecords records;
  private final Spool spool;
  private final LossReport losses;
  private final IntakeCounts counts;
  private final Accounts accounts;
  private final WaitingRoom<Waiting> waiting = new WaitingRoom<>();
  private final AtomicLong held = new AtomicLong();
  private final Deque<Flight> flights = new ArrayDeque<>();
  private final List<Waiting> unsynced = new ArrayList<>();
  private final ExecutorService receipts =
      Executors.newSingleThreadExecutor(Thread.ofPlatform().daemon().name("receipts").factory());
  private volatile @Nullable Thread sender;
  private volatile String lastReason = "";
  private volatile boolean isRefused;
  private boolean isSpooling;
  private long unsyncedSince;

  KafkaEventPublisher(
      KafkaTemplate<String, String> kafka,
      EventRecords records,
      Spool spool,
      LossReport losses,
      IntakeCounts counts,
      Accounts accounts,
      MeterRegistry metrics) {
    this.kafka = kafka;
    this.records = records;
    this.spool = spool;
    this.losses = losses;
    this.counts = counts;
    this.accounts = accounts;
    metrics.gauge("faultline.intake.queue.depth", waiting, WaitingRoom::size);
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
      return kafka.partitionsFor(EventRecords.TOPIC);
    } catch (KafkaException | org.apache.kafka.common.KafkaException notYet) {
      kafka.getProducerFactory().reset();
      throw notYet;
    }
  }

  @Override
  public void start() {
    spool.open();
    isSpooling = !spool.isReplayed();
    isRefused = false;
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
      spool.close();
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
    ProducerRecord<String, String> record = records.ofNew(event);
    if (held.addAndGet(receipt.heldBytes()) > MOST_HELD_BYTES && receipt.heldBytes() > 0) {
      lost(event, receipt, Loss.Reason.QUEUE_FULL, "too many events wait for an answer already");
    } else if (!waiting.offer(
        new Waiting(record, event, receipt),
        record.value().getBytes(StandardCharsets.UTF_8).length)) {
      lost(event, receipt, Loss.Reason.QUEUE_FULL, "64 MiB of events wait already");
    }
  }

  private void send() {
    while (!waiting.isOver()) {
      if (isSpooling) {
        spoolNext();
      } else {
        sendNext();
      }
    }
    if (!isSpooling) {
      beginSpooling();
    }
    sync();
  }

  private void sendNext() {
    Waiting next = waiting.next(LOOK_MILLIS);
    if (next != null) {
      flights.addLast(new Flight(next, handOver(next), System.nanoTime()));
    }
    while (!flights.isEmpty() && flights.getFirst().stored().getNow(false)) {
      flights.removeFirst();
    }
    if (isRefused || waiting.isNearlyFull() || isUnanswered()) {
      LOG.warn("Kafka does not keep up, events go to the disk: {}", lastReason);
      beginSpooling();
    }
  }

  private boolean isUnanswered() {
    return !flights.isEmpty() && System.nanoTime() - flights.getFirst().since() > LONGEST_ANSWER;
  }

  private CompletableFuture<Boolean> handOver(Waiting next) {
    try {
      return kafka
          .send(next.record())
          .handle(
              (sent, failure) -> {
                if (failure == null) {
                  accounts.published(next.event());
                  end(next.receipt(), next.receipt().whenStored());
                  return true;
                }
                return refused(next, failure);
              });
    } catch (KafkaException outage) {
      return CompletableFuture.completedFuture(refused(next, outage));
    }
  }

  private boolean refused(Waiting next, Throwable failure) {
    if (Spool.isTooLarge(failure)) {
      lost(next.event(), next.receipt(), Loss.Reason.REFUSED_BY_KAFKA, reason(failure));
      return true;
    }
    lastReason = reason(failure);
    isRefused = true;
    return false;
  }

  private void beginSpooling() {
    long left =
        isRefused || flights.isEmpty()
            ? 0
            : LONGEST_ANSWER - (System.nanoTime() - flights.getFirst().since());
    Answers.awaitOrGiveUpAll(kafka, flights.stream().map(Flight::stored).toList(), left);
    isSpooling = true;
    isRefused = false;
    for (Flight one = flights.pollFirst(); one != null; one = flights.pollFirst()) {
      if (!one.stored().join()) {
        spool(one.waiting());
      }
    }
  }

  private void spoolNext() {
    if (unsynced.isEmpty() && hasCaughtUp()) {
      isSpooling = false;
      LOG.info("the spool is empty, events go to Kafka again");
      return;
    }
    Waiting next = waiting.next(unsynced.isEmpty() ? LOOK_MILLIS : 1);
    if (next != null) {
      spool(next);
    }
    if (!unsynced.isEmpty()
        && (next == null || System.nanoTime() - unsyncedSince > LONGEST_UNSYNCED)) {
      sync();
    }
  }

  private boolean hasCaughtUp() {
    long begun = System.nanoTime();
    while (spool.isNearlyReplayed()
        && !spool.isReplayed()
        && !waiting.isNearlyFull()
        && System.nanoTime() - begun < LONGEST_CATCH_UP) {
      LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(CATCH_UP_LOOK_MILLIS));
    }
    return spool.isReplayed();
  }

  private void spool(Waiting next) {
    try {
      if (spool.append(next.record().value().getBytes(StandardCharsets.UTF_8))) {
        unsyncedSince = unsynced.isEmpty() ? System.nanoTime() : unsyncedSince;
        unsynced.add(next);
      } else {
        lost(next.event(), next.receipt(), Loss.Reason.SPOOL_FULL, "the spool is full");
      }
    } catch (IOException noRoom) {
      lost(next.event(), next.receipt(), Loss.Reason.SPOOL_FULL, noRoom.toString());
    }
  }

  private void sync() {
    try {
      spool.sync();
      for (Waiting one : unsynced) {
        accounts.spooled(one.event());
        end(one.receipt(), one.receipt().whenStored());
      }
    } catch (IOException broken) {
      for (Waiting one : unsynced) {
        lost(one.event(), one.receipt(), Loss.Reason.SPOOL_FULL, broken.toString());
      }
    }
    unsynced.clear();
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

  private void lost(SourceEvent event, Receipt receipt, Loss.Reason why, String reason) {
    accounts.dropped(event, why);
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
