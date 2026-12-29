package dev.faultline.intake.adapter.out.kafka;

import dev.faultline.intake.adapter.out.kafka.SpoolLane.Batch;
import dev.faultline.intake.application.Accounts;
import dev.faultline.intake.application.IntakeCounts;
import dev.faultline.intake.application.Replayed;
import dev.faultline.intake.application.RunStore;
import dev.faultline.intake.application.SpoolPosition;
import dev.faultline.intake.domain.Damaged;
import dev.faultline.intake.domain.SourceEvent;
import io.micrometer.core.instrument.MeterRegistry;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.common.errors.RecordTooLargeException;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.KafkaException;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;

@Component
class Spool {

  private static final Logger LOG = LoggerFactory.getLogger(Spool.class);
  private static final long FILE_BYTES = 64L * 1024 * 1024;
  private static final long NEARLY_DONE = 1024 * 1024;
  private static final int AT_ONCE = 500;
  private static final long IDLE_MILLIS = 100;
  private static final long AFTER_A_FAILURE_MILLIS = 1_000;
  private static final long LONGEST_ANSWER = TimeUnit.SECONDS.toNanos(4);
  private static final Duration LONGEST_GOODBYE = Duration.ofSeconds(8);

  private record OnItsWay(SourceEvent event, CompletableFuture<?> answer) {}

  private final KafkaTemplate<String, String> kafka;
  private final EventRecords records;
  private final Accounts accounts;
  private final IntakeCounts counts;
  private final RunStore runs;
  private final String instance;
  private final Path folder;
  private final long mostBytes;
  private volatile @Nullable SpoolLane lane;
  private volatile @Nullable SpoolPosition position;
  private volatile boolean isFlowing;
  private volatile boolean isOpen;
  private @Nullable SpoolPosition removedTo;
  private @Nullable Thread replay;

  Spool(
      KafkaTemplate<String, String> kafka,
      EventRecords records,
      Accounts accounts,
      IntakeCounts counts,
      RunStore runs,
      MeterRegistry metrics,
      @Value("${faultline.snmp.instance}") String instance,
      @Value("${faultline.spool.folder}") Path folder,
      @Value("${faultline.spool.most-bytes}") long mostBytes) {
    this.kafka = kafka;
    this.records = records;
    this.accounts = accounts;
    this.counts = counts;
    this.runs = runs;
    this.instance = instance;
    this.folder = folder;
    this.mostBytes = mostBytes;
    metrics.gauge("faultline.intake.spool.bytes", this, Spool::bytes);
  }

  void open() {
    SpoolPosition from = position == null ? runs.position(instance) : position;
    try {
      lane = new SpoolLane(folder, FILE_BYTES, mostBytes, from);
    } catch (IOException unusable) {
      throw new UncheckedIOException("the spool folder " + folder + " cannot be used", unusable);
    }
    position = from;
    isFlowing = false;
    isOpen = true;
    replay = Thread.ofPlatform().name("spool-replay").start(this::replay);
  }

  void close() throws InterruptedException {
    isOpen = false;
    synchronized (this) {
      notifyAll();
    }
    if (!replay.join(LONGEST_GOODBYE)) {
      LOG.warn("the replay of the spool did not end in time");
    }
    try {
      lane.close();
    } catch (IOException broken) {
      LOG.warn("the spool did not close: {}", broken.toString());
    }
  }

  boolean append(byte[] event) throws IOException {
    return lane.append(event);
  }

  void sync() throws IOException {
    lane.sync();
    synchronized (this) {
      notifyAll();
    }
  }

  boolean isReplayed() {
    return lane.left(position) == 0;
  }

  boolean isNearlyReplayed() {
    return isFlowing && lane.left(position) < NEARLY_DONE;
  }

  private double bytes() {
    SpoolLane open = lane;
    return open == null ? 0 : open.bytes();
  }

  private void replay() {
    while (isOpen) {
      long pause;
      try {
        removeOldFiles();
        pause = replayOnce();
      } catch (IOException | RuntimeException failure) {
        LOG.warn("the spool cannot be replayed now: {}", failure.toString());
        pause = AFTER_A_FAILURE_MILLIS;
      }
      if (pause > 0 && !rested(pause)) {
        return;
      }
    }
  }

  private void removeOldFiles() throws IOException {
    SpoolPosition stored = accounts.storedPosition();
    if (stored != null && !stored.equals(removedTo)) {
      lane.removeBefore(stored);
      removedTo = stored;
    }
  }

  private long replayOnce() throws IOException {
    Batch batch = lane.read(position, AT_ONCE);
    if (batch.next().equals(position)) {
      return IDLE_MILLIS;
    }
    List<OnItsWay> sent = send(batch.records());
    Answers.awaitOrGiveUpAll(kafka, sent.stream().map(OnItsWay::answer).toList(), LONGEST_ANSWER);
    List<SourceEvent> stored = new ArrayList<>();
    List<SourceEvent> refused = new ArrayList<>();
    for (OnItsWay one : sent) {
      Throwable failure = one.answer().handle((answer, thrown) -> thrown).join();
      if (failure == null) {
        stored.add(one.event());
      } else if (isTooLarge(failure)) {
        refused.add(one.event());
      } else {
        isFlowing = false;
        return AFTER_A_FAILURE_MILLIS;
      }
    }
    settle(
        new Replayed(
            stored, refused, batch.damaged().stream().map(Damaged::of).toList(), batch.next()));
    isFlowing = true;
    return 0;
  }

  private List<OnItsWay> send(List<byte[]> contents) {
    List<OnItsWay> sent = new ArrayList<>();
    for (byte[] content : contents) {
      OnItsWay one = handOver(content);
      sent.add(one);
      if (one.answer().isCompletedExceptionally() && !isTooLarge(one.answer().exceptionNow())) {
        return sent;
      }
    }
    return sent;
  }

  private OnItsWay handOver(byte[] content) {
    SourceEvent event = records.read(content);
    try {
      return new OnItsWay(
          event, kafka.send(records.of(event, new String(content, StandardCharsets.UTF_8))));
    } catch (KafkaException away) {
      return new OnItsWay(event, CompletableFuture.failedFuture(away));
    }
  }

  private void settle(Replayed done) {
    accounts.replayed(done);
    position = done.position();
    if (done.lost() > 0) {
      counts.lost(done.lost());
      LOG.warn(
          "{} records of the spool were damaged, {} were refused by Kafka",
          done.damaged().size(),
          done.refused().size());
    }
  }

  static boolean isTooLarge(Throwable failure) {
    return failure instanceof RecordTooLargeException
        || failure.getCause() instanceof RecordTooLargeException;
  }

  private synchronized boolean rested(long millis) {
    try {
      if (isOpen) {
        wait(millis);
      }
      return true;
    } catch (InterruptedException hurried) {
      Thread.currentThread().interrupt();
      return false;
    }
  }
}
