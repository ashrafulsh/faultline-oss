package dev.faultline.platform.messaging;

import com.rabbitmq.client.ShutdownSignalException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.AmqpException;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitOperations;
import org.springframework.amqp.rabbit.core.RabbitTemplate;

final class RabbitSender implements Sender {

  private record Published(Row row, CorrelationData receipt) {

    boolean arrived() {
      CompletableFuture<CorrelationData.Confirm> answer = receipt.getFuture();
      return answer.isDone()
          && !answer.isCompletedExceptionally()
          && answer.join().ack()
          && receipt.getReturned() == null;
    }
  }

  private static final Logger LOG = LoggerFactory.getLogger(RabbitSender.class);
  private static final Duration PATIENCE = Duration.ofSeconds(5);

  private final RabbitTemplate rabbit;

  RabbitSender(RabbitTemplate rabbit) {
    this.rabbit = rabbit;
  }

  @Override
  public Result send(List<Row> rows) {
    Map<String, List<Row>> queues =
        rows.stream()
            .collect(Collectors.groupingBy(Row::topic, LinkedHashMap::new, Collectors.toList()));
    List<Row> sent = new ArrayList<>(rows.size());
    List<Refused> refused = new ArrayList<>();
    try {
      queues.forEach(
          (topic, waiting) -> {
            List<Row> arrived = arrived(topic.substring(Outbox.QUEUE.length()), waiting);
            sent.addAll(arrived);
            if (arrived.size() < waiting.size()) {
              refused.add(new Refused(topic, null, 0));
            }
          });
    } catch (AmqpException away) {
      LOG.warn("RabbitMQ is away: {}", away.toString());
    }
    if (!refused.isEmpty()) {
      LOG.warn("RabbitMQ did not take all jobs, held back are {}", refused);
    }
    return new Result(sent, refused);
  }

  private List<Row> arrived(String queue, List<Row> rows) {
    List<Published> published = new ArrayList<>(rows.size());
    try {
      rabbit.invoke(
          channel -> {
            rows.forEach(row -> published.add(publish(channel, queue, row)));
            return null;
          });
    } catch (AmqpException failure) {
      if (!isOfThisQueueOnly(failure)) {
        throw failure;
      }
      LOG.warn("RabbitMQ refuses jobs for {}: {}", queue, failure.toString());
    }
    CompletableFuture<?> all =
        CompletableFuture.allOf(
            published.stream()
                .map(one -> one.receipt().getFuture())
                .toArray(CompletableFuture<?>[]::new));
    try {
      all.get(PATIENCE.toMillis(), TimeUnit.MILLISECONDS);
    } catch (InterruptedException stopped) {
      Thread.currentThread().interrupt();
    } catch (ExecutionException | TimeoutException incomplete) {
      LOG.warn("not every job for {} was confirmed: {}", queue, incomplete.toString());
    }
    return published.stream().filter(Published::arrived).map(Published::row).toList();
  }

  private static boolean isOfThisQueueOnly(Throwable failure) {
    for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
      if (cause instanceof ShutdownSignalException closed) {
        return !closed.isHardError();
      }
    }
    return false;
  }

  private static Published publish(RabbitOperations channel, String queue, Row row) {
    CorrelationData receipt = new CorrelationData(row.id().toString());
    channel.send(queue, queue, message(row), receipt);
    return new Published(row, receipt);
  }

  private static Message message(Row row) {
    MessageProperties properties = new MessageProperties();
    properties.setContentType(MessageProperties.CONTENT_TYPE_JSON);
    properties.setMessageId(row.id().toString());
    Headers.all(row.id(), row.tenantId(), row.type(), row.headers()).forEach(properties::setHeader);
    properties.setHeader(Headers.KEY, row.key());
    return new Message(row.payload().getBytes(StandardCharsets.UTF_8), properties);
  }
}
