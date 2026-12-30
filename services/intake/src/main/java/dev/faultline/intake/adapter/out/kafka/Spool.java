package dev.faultline.intake.adapter.out.kafka;

import dev.faultline.intake.adapter.out.kafka.SpoolLane.Batch;
import dev.faultline.intake.application.Accounts;
import dev.faultline.intake.application.IntakeCounts;
import dev.faultline.intake.application.Replayed;
import dev.faultline.intake.application.SpoolPosition;
import dev.faultline.intake.domain.Damaged;
import dev.faultline.intake.domain.SourceEvent;
import dev.faultline.intake.domain.TokenBucket;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import org.apache.kafka.common.errors.RecordTooLargeException;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.KafkaException;
import org.springframework.kafka.core.KafkaTemplate;
import tools.jackson.core.JacksonException;

class Spool {

  private static final Logger LOG = LoggerFactory.getLogger(Spool.class);
  private static final long FILE_BYTES = 64L * 1024 * 1024;
  private static final long NEARLY_DONE = 1024 * 1024;
  private static final int AT_ONCE = 500;
  private static final long IDLE_MILLIS = 100;
  private static final long AFTER_A_FAILURE_MILLIS = 1_000;
  private static final long LONGEST_ANSWER = TimeUnit.SECONDS.toNanos(4);
  private static final Duration LONGEST_GOODBYE = Duration.ofSeconds(8);

  record Tools(
      KafkaTemplate<String, String> kafka,
      EventRecords records,
      Accounts accounts,
      IntakeCounts counts) {}

  private record OnItsWay(SourceEvent event, CompletableFuture<?> answer) {}

  private final KafkaTemplate<String, String> kafka;
  private final EventRecords records;
  private final Accounts accounts;
  private final IntakeCounts counts;
  private final String name;
  private final SpoolLane lane;
  private final @Nullable TokenBucket quota;
  private volatile BooleanSupplier isItsTurn;
  private final SpoolPosition storedBefore;
  private volatile SpoolPosition position;
  private volatile boolean isFlowing;
  private volatile boolean isOpen;
  private @Nullable SpoolPosition removedTo;
  private final Thread replay;

  Spool(
      Tools tools,
      String name,
      Path folder,
      SpoolRoom room,
      SpoolPosition from,
      @Nullable TokenBucket quota,
      BooleanSupplier isItsTurn) {
    kafka = tools.kafka();
    records = tools.records();
    accounts = tools.accounts();
    counts = tools.counts();
    this.name = name;
    this.quota = quota;
    this.isItsTurn = isItsTurn;
    try {
      lane = new SpoolLane(folder, FILE_BYTES, room, from);
    } catch (IOException unusable) {
      throw new UncheckedIOException("the spool folder " + folder + " cannot be used", unusable);
    }
    storedBefore = from;
    position = from;
    isOpen = true;
    replay = Thread.ofPlatform().name("spool-" + name).start(this::replay);
  }

  void startWhen(BooleanSupplier isItsTurn) {
    this.isItsTurn = isItsTurn;
  }

  void endSoon() {
    isOpen = false;
    synchronized (this) {
      notifyAll();
    }
  }

  private void endReplay() throws InterruptedException {
    endSoon();
    if (!replay.join(LONGEST_GOODBYE)) {
      LOG.warn("the replay of the spool did not end in time");
    }
  }

  void close() throws InterruptedException {
    endReplay();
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

  boolean isIdle() {
    return lane.isReadTo(position);
  }

  boolean isNearlyReplayed() {
    return isFlowing && lane.left(position) < NEARLY_DONE;
  }

  SpoolPosition position() {
    return position;
  }

  boolean isStoredToItsEnd() {
    return isIdle() && position.equals(storedPosition());
  }

  private SpoolPosition storedPosition() {
    return Objects.requireNonNullElse(accounts.storedPosition(name), storedBefore);
  }

  void delete() throws InterruptedException {
    endReplay();
    try {
      lane.delete();
    } catch (IOException broken) {
      LOG.warn("the empty lane {} is not deleted: {}", name, broken.toString());
    }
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
    SpoolPosition stored = storedPosition();
    if (!stored.equals(removedTo)) {
      lane.removeBefore(stored);
      removedTo = stored;
    }
  }

  private long replayOnce() throws IOException {
    if (!isItsTurn.getAsBoolean()) {
      return IDLE_MILLIS;
    }
    int most = quota == null ? AT_ONCE : quota.takeUpTo(AT_ONCE);
    int used = 0;
    try {
      Batch batch = most == 0 ? null : lane.read(position, most);
      if (batch == null || batch.next().equals(position)) {
        return IDLE_MILLIS;
      }
      if (!isStored(batch)) {
        isFlowing = false;
        return AFTER_A_FAILURE_MILLIS;
      }
      used = batch.records().size();
      isFlowing = true;
      return 0;
    } finally {
      if (quota != null) {
        quota.giveBack(most - used);
      }
    }
  }

  private boolean isStored(Batch batch) {
    List<Damaged> damaged = new ArrayList<>(batch.damaged().stream().map(Damaged::of).toList());
    List<OnItsWay> sent = send(batch.records(), damaged);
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
        return false;
      }
    }
    settle(new Replayed(name, stored, refused, damaged, batch.next()));
    return true;
  }

  private List<OnItsWay> send(List<byte[]> contents, List<Damaged> damaged) {
    List<OnItsWay> sent = new ArrayList<>();
    for (byte[] content : contents) {
      OnItsWay one = handOver(content);
      if (one == null) {
        damaged.add(Damaged.of(content));
        continue;
      }
      sent.add(one);
      if (one.answer().isCompletedExceptionally() && !isTooLarge(one.answer().exceptionNow())) {
        return sent;
      }
    }
    return sent;
  }

  private @Nullable OnItsWay handOver(byte[] content) {
    SourceEvent event;
    try {
      event = records.read(content);
    } catch (JacksonException ofAnotherVersion) {
      return null;
    }
    try {
      return new OnItsWay(
          event, kafka.send(records.of(event, new String(content, StandardCharsets.UTF_8))));
    } catch (KafkaException | IllegalStateException away) {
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
