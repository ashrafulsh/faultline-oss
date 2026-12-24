package dev.faultline.platform.messaging;

import io.micrometer.core.instrument.MeterRegistry;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Collectors;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.config.TopicConfig;
import org.apache.kafka.common.errors.RecordTooLargeException;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.kafka.KafkaException;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.KafkaAdmin;
import org.springframework.kafka.core.KafkaTemplate;

final class DeadLetterTopics {

  record Letter(ConsumerRecord<String, String> failed, Throwable failure) {}

  private record Sent(ConsumerRecord<String, String> record, CompletableFuture<?> answer) {

    boolean arrived() {
      return answer.isDone() && !answer.isCompletedExceptionally();
    }
  }

  private static final Logger LOG = LoggerFactory.getLogger(DeadLetterTopics.class);
  private static final Duration KEPT = Duration.ofDays(14);

  private final KafkaTemplate<String, String> kafka;
  private final KafkaAdmin topics;
  private final MeterRegistry metrics;

  DeadLetterTopics(KafkaTemplate<String, String> kafka, KafkaAdmin topics, MeterRegistry metrics) {
    this.kafka = kafka;
    this.topics = topics;
    this.metrics = metrics;
  }

  static String name(String topic, String group) {
    return topic + ".dlt." + group;
  }

  static NewTopic topicOf(EventConsumer consumer) {
    return TopicBuilder.name(name(consumer.topic(), consumer.group()))
        .partitions(1)
        .replicas(1)
        .config(TopicConfig.RETENTION_MS_CONFIG, Long.toString(KEPT.toMillis()))
        .build();
  }

  Set<ConsumerRecord<String, String>> keep(String group, List<Letter> letters) {
    List<Sent> sent = new ArrayList<>(letters.size());
    for (Letter letter : letters) {
      sent.add(new Sent(letter.failed(), sent(group, letter)));
      if (sent.getLast().answer().isCompletedExceptionally()) {
        break;
      }
    }
    waitForTheAnswers();
    Set<ConsumerRecord<String, String>> kept =
        sent.stream().filter(Sent::arrived).map(Sent::record).collect(Collectors.toSet());
    kept.forEach(
        record ->
            metrics.counter("faultline.dlt", "topic", record.topic(), "group", group).increment());
    if (kept.size() < letters.size()) {
      LOG.warn("{} of {} dead letters cannot be stored now", letters.size() - kept.size(), group);
      topics.initialize();
    }
    return kept;
  }

  private void waitForTheAnswers() {
    try {
      kafka.flush();
    } catch (org.apache.kafka.common.KafkaException stopped) {
      LOG.warn("nobody waits for the dead letters any more: {}", stopped.toString());
    }
  }

  private CompletableFuture<?> sent(String group, Letter letter) {
    CompletableFuture<?> whole = sent(record(group, letter, letter.failed().value()));
    if (!whole.isCompletedExceptionally()
        || !(NestedExceptionUtils.getMostSpecificCause(whole.exceptionNow())
            instanceof RecordTooLargeException)) {
      return whole;
    }
    ProducerRecord<String, String> emptied = record(group, letter, null);
    emptied.headers().add(Headers.EMPTIED, bytes("true"));
    return sent(emptied);
  }

  private CompletableFuture<?> sent(ProducerRecord<String, String> letter) {
    try {
      return kafka.send(letter);
    } catch (KafkaException refused) {
      return CompletableFuture.failedFuture(refused);
    }
  }

  private static ProducerRecord<String, String> record(
      String group, Letter letter, @Nullable String value) {
    ConsumerRecord<String, String> failed = letter.failed();
    ProducerRecord<String, String> record =
        new ProducerRecord<>(
            name(failed.topic(), group), null, failed.key(), value, failed.headers());
    record.headers().add(Headers.REASON, bytes(reasonOf(letter.failure())));
    record.headers().add(Headers.OFFSET, bytes(failed.partition() + ":" + failed.offset()));
    return record;
  }

  static String reasonOf(Throwable failure) {
    if (failure instanceof MessageRefused refused) {
      return refused.getMessage();
    }
    Throwable root = failure;
    while (root.getCause() != null) {
      root = root.getCause();
    }
    return root.getClass().getSimpleName();
  }

  private static byte[] bytes(String text) {
    return text.getBytes(StandardCharsets.UTF_8);
  }
}
