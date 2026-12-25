package dev.faultline.platform.messaging;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.errors.InvalidTopicException;
import org.apache.kafka.common.errors.RecordTooLargeException;
import org.apache.kafka.common.errors.TopicAuthorizationException;
import org.apache.kafka.common.errors.UnknownTopicOrPartitionException;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.kafka.KafkaException;
import org.springframework.kafka.core.KafkaOperations;
import org.springframework.kafka.core.KafkaTemplate;

final class KafkaSender implements Sender {

  private record Answer(Row row, CompletableFuture<?> given) {}

  private static final Logger LOG = LoggerFactory.getLogger(KafkaSender.class);

  private static final String NOTHING = "null";

  private final KafkaTemplate<String, String> kafka;

  KafkaSender(KafkaTemplate<String, String> transactional) {
    kafka = transactional;
  }

  @Override
  public Result send(List<Row> rows) {
    List<Answer> answers = new ArrayList<>(rows.size());
    try {
      kafka.executeInTransaction(
          transaction -> {
            for (Row row : rows) {
              answers.add(new Answer(row, sent(transaction, row)));
              if (answers.getLast().given().isCompletedExceptionally()) {
                throw new KafkaException("not taken", answers.getLast().given().exceptionNow());
              }
            }
            transaction.flush();
            return true;
          });
      return new Result(rows, List.of());
    } catch (KafkaException | org.apache.kafka.common.KafkaException failure) {
      List<Refused> refused =
          answers.stream().map(KafkaSender::refusal).filter(Objects::nonNull).toList();
      LOG.warn(
          "Kafka did not take a batch of {} messages, held back are {}: {}",
          rows.size(),
          refused,
          NestedExceptionUtils.getMostSpecificCause(failure).toString());
      return new Result(List.of(), refused);
    }
  }

  private static CompletableFuture<?> sent(KafkaOperations<String, String> transaction, Row row) {
    try {
      return transaction.send(record(row));
    } catch (KafkaException refused) {
      return CompletableFuture.failedFuture(refused);
    }
  }

  private static @Nullable Refused refusal(Answer answer) {
    if (!answer.given().isCompletedExceptionally()) {
      return null;
    }
    Row row = answer.row();
    Throwable cause = NestedExceptionUtils.getMostSpecificCause(answer.given().exceptionNow());
    if (cause instanceof RecordTooLargeException) {
      return new Refused(row.topic(), row.key(), row.seq());
    }
    return cause instanceof UnknownTopicOrPartitionException
            || cause instanceof TopicAuthorizationException
            || cause instanceof InvalidTopicException
        ? new Refused(row.topic(), null, 0)
        : null;
  }

  private static ProducerRecord<String, String> record(Row row) {
    ProducerRecord<String, String> message =
        new ProducerRecord<>(
            row.topic(), row.key(), NOTHING.equals(row.payload()) ? null : row.payload());
    Headers.write(message, row.id(), row.tenantId(), row.type(), row.headers());
    return message;
  }
}
