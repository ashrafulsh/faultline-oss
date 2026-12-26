package dev.faultline.platform.messaging;

import dev.faultline.platform.messaging.DeadLetterTopics.Letter;
import dev.faultline.platform.tenancy.Tenant;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.common.KafkaException;
import org.apache.kafka.common.TopicPartition;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

final class PollListener {

  interface Pauses {
    void pause(TopicPartition partition, Duration delay);
  }

  private record Stop(long offset, int tries, Duration delay) {}

  private record Received(
      ConsumerRecord<String, String> record,
      @Nullable Message message,
      @Nullable MessageRefused refusal) {

    TopicPartition partition() {
      return new TopicPartition(record.topic(), record.partition());
    }
  }

  private static final Logger LOG = LoggerFactory.getLogger(PollListener.class);
  private static final List<Duration> RETRIES =
      List.of(Duration.ofMillis(200), Duration.ofSeconds(1), Duration.ofSeconds(5));
  private static final Duration DURING_AN_OUTAGE = Duration.ofSeconds(5);

  private final EventConsumer consumer;
  private final MessageWork work;
  private final DeadLetterTopics dead;
  private final MessageWork.Source source;
  private final Map<TopicPartition, Stop> stops = new ConcurrentHashMap<>();

  PollListener(EventConsumer consumer, MessageWork work, DeadLetterTopics dead) {
    this.consumer = consumer;
    this.work = work;
    this.dead = dead;
    this.source = new MessageWork.Source("kafka", consumer.topic(), consumer.group());
  }

  void forget(Iterable<TopicPartition> partitions) {
    partitions.forEach(stops::remove);
  }

  void handle(List<ConsumerRecord<String, String>> poll, Consumer<?, ?> kafka, Pauses pauses) {
    Map<TopicPartition, Stop> earlier = new HashMap<>(stops);
    Map<TopicPartition, Long> next = new LinkedHashMap<>();
    poll.forEach(
        record ->
            next.put(new TopicPartition(record.topic(), record.partition()), record.offset() + 1));
    forget(next.keySet());
    List<Received> received = read(poll);
    if (received == null) {
      poll.forEach(record -> stop(new Received(record, null, null), 0, DURING_AN_OUTAGE));
    } else {
      handle(received, earlier);
    }
    finish(next, kafka, pauses);
  }

  private void handle(List<Received> received, Map<TopicPartition, Stop> earlier) {
    Map<UUID, List<Received>> byTenant = new LinkedHashMap<>();
    List<Received> refused = new ArrayList<>();
    for (Received one : received) {
      Stop stop = earlier.get(one.partition());
      if (one.message() == null) {
        refused.add(one);
      } else if (stop != null && stop.offset() == one.record().offset()) {
        handleAlone(one, earlier);
      } else {
        byTenant.computeIfAbsent(one.message().tenantId(), tenant -> new ArrayList<>()).add(one);
      }
    }
    byTenant.forEach((tenant, batch) -> handleTogether(tenant, batch, earlier));
    setAside(refused.stream().filter(one -> !isBehindAStop(one)).toList());
  }

  private void setAside(List<Received> refused) {
    if (refused.isEmpty()) {
      return;
    }
    Set<ConsumerRecord<String, String>> kept =
        dead.keep(
            consumer.group(),
            refused.stream().map(one -> new Letter(one.record(), one.refusal())).toList());
    LOG.warn(
        "{} refused {} records, {} are dead letters now, the first is {}: {}",
        consumer.group(),
        refused.size(),
        kept.size(),
        placeOf(refused.getFirst()),
        DeadLetterTopics.reasonOf(refused.getFirst().refusal()));
    refused.stream()
        .filter(one -> !kept.contains(one.record()))
        .forEach(one -> stop(one, 0, DURING_AN_OUTAGE));
  }

  private @Nullable List<Received> read(List<ConsumerRecord<String, String>> poll) {
    List<Received> received =
        poll.stream()
            .filter(record -> record.value() != null || !consumer.skipsEmptyRecords())
            .map(
                record -> {
                  try {
                    return new Received(record, Headers.read(record), null);
                  } catch (MessageRefused refusal) {
                    return new Received(record, null, refusal);
                  }
                })
            .toList();
    Set<UUID> named =
        received.stream()
            .filter(one -> one.message() != null)
            .map(one -> one.message().tenantId())
            .collect(Collectors.toSet());
    try {
      Set<UUID> known = named.isEmpty() ? named : known(named);
      return received.stream()
          .map(
              one ->
                  one.message() == null || known.contains(one.message().tenantId())
                      ? one
                      : new Received(
                          one.record(), null, new MessageRefused(Headers.BAD_TENANT, null)))
          .toList();
    } catch (RuntimeException failure) {
      LOG.warn("{} waits for the database", consumer.group());
      return null;
    }
  }

  private Set<UUID> known(Set<UUID> named) {
    if (consumer instanceof TenantListener) {
      return named.stream()
          .filter(tenant -> !tenant.equals(Tenant.PLATFORM))
          .collect(Collectors.toSet());
    }
    return work.known(named);
  }

  private void handleTogether(
      UUID tenant, List<Received> batch, Map<TopicPartition, Stop> earlier) {
    List<Received> open = batch.stream().filter(one -> !isBehindAStop(one)).toList();
    if (open.isEmpty()) {
      return;
    }
    try {
      work.process(source, tenant, open.stream().map(Received::message).toList(), consumer::handle);
    } catch (RuntimeException failure) {
      if (work.isOutage(failure)) {
        LOG.warn("{} waits for the database", consumer.group());
        open.forEach(one -> stop(one, 0, DURING_AN_OUTAGE));
      } else if (open.size() == 1) {
        failed(open.getFirst(), 1, failure);
      } else {
        open.forEach(one -> handleAlone(one, earlier));
      }
    }
  }

  private void handleAlone(Received one, Map<TopicPartition, Stop> earlier) {
    if (isBehindAStop(one)) {
      return;
    }
    Stop stop = earlier.get(one.partition());
    int tries = stop != null && stop.offset() == one.record().offset() ? stop.tries() : 0;
    try {
      work.process(source, one.message().tenantId(), List.of(one.message()), consumer::handle);
    } catch (RuntimeException failure) {
      if (work.isOutage(failure)) {
        LOG.warn("{} waits for the database", consumer.group());
        stop(one, tries, DURING_AN_OUTAGE);
      } else {
        failed(one, tries + 1, failure);
      }
    }
  }

  private void failed(Received one, int tries, RuntimeException failure) {
    if (tries == 1) {
      LOG.warn(
          "{} cannot handle {}: {}",
          consumer.group(),
          placeOf(one),
          DeadLetterTopics.reasonOf(failure),
          MessageWork.withoutText(failure));
    }
    if (tries <= RETRIES.size() && !MessageWork.neverHeals(failure)) {
      stop(one, tries, RETRIES.get(tries - 1));
    } else if (isKept(one, failure)) {
      LOG.error("{} gave up on {}, it is a dead letter now", consumer.group(), placeOf(one));
    } else {
      stop(one, tries - 1, DURING_AN_OUTAGE);
    }
  }

  private boolean isKept(Received one, RuntimeException failure) {
    return !dead.keep(consumer.group(), List.of(new Letter(one.record(), failure))).isEmpty();
  }

  private void finish(Map<TopicPartition, Long> next, Consumer<?, ?> kafka, Pauses pauses) {
    Map<TopicPartition, OffsetAndMetadata> commits = new HashMap<>();
    next.forEach(
        (partition, end) -> {
          Stop stop = stops.get(partition);
          commits.put(partition, new OffsetAndMetadata(stop == null ? end : stop.offset()));
          if (stop != null) {
            kafka.seek(partition, stop.offset());
            pauses.pause(partition, stop.delay());
          }
        });
    try {
      kafka.commitSync(commits);
    } catch (KafkaException notCommitted) {
      LOG.warn("{} could not commit, the inbox drops what comes again", consumer.group());
    }
  }

  private boolean isBehindAStop(Received one) {
    Stop stop = stops.get(one.partition());
    return stop != null && stop.offset() <= one.record().offset();
  }

  private void stop(Received one, int tries, Duration delay) {
    if (!isBehindAStop(one)) {
      stops.put(one.partition(), new Stop(one.record().offset(), tries, delay));
    }
  }

  private static String placeOf(Received one) {
    return one.partition() + "@" + one.record().offset();
  }
}
