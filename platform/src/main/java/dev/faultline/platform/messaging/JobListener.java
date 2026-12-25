package dev.faultline.platform.messaging;

import com.rabbitmq.client.Channel;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.rabbit.listener.api.ChannelAwareMessageListener;
import tools.jackson.core.JacksonException;

final class JobListener implements ChannelAwareMessageListener {

  private static final Logger LOG = LoggerFactory.getLogger(JobListener.class);
  private static final Duration DATABASE_AWAY = Duration.ofSeconds(5);
  private static final String REPEAT = "x-delivery-count";
  private static final long REPEATS = 8;

  private final JobConsumer consumer;
  private final MessageWork work;
  private final Counter dead;

  JobListener(JobConsumer consumer, MessageWork work, MeterRegistry metrics) {
    this.consumer = consumer;
    this.work = work;
    this.dead = DeadLetterTopics.counter(metrics, consumer.queue(), consumer.queue());
  }

  @Override
  public void onMessage(org.springframework.amqp.core.Message delivered, Channel channel)
      throws IOException, InterruptedException {
    long tag = delivered.getMessageProperties().getDeliveryTag();
    try {
      Message job = read(delivered);
      work.process(
          new MessageWork.Source("rabbitmq", consumer.queue(), consumer.queue()),
          job.tenantId(),
          List.of(job),
          fresh -> consumer.handle(fresh.getFirst()));
    } catch (RuntimeException failure) {
      giveBack(channel, tag, failure, isLast(delivered));
      return;
    }
    channel.basicAck(tag, false);
  }

  private void giveBack(Channel channel, long tag, RuntimeException failure, boolean last)
      throws IOException, InterruptedException {
    if (work.isOutage(failure)) {
      LOG.warn("{} waits for the database: {}", consumer.queue(), failure.toString());
      Thread.sleep(DATABASE_AWAY);
      channel.basicNack(tag, false, true);
      return;
    }
    boolean again = !last && !MessageWork.neverHeals(failure);
    LOG.warn(
        "a job of {} failed, tried again: {}, {}",
        consumer.queue(),
        again,
        DeadLetterTopics.reasonOf(failure),
        MessageWork.withoutText(failure));
    channel.basicReject(tag, again);
    if (!again) {
      dead.increment();
    }
  }

  private static boolean isLast(org.springframework.amqp.core.Message delivered) {
    return delivered.getMessageProperties().getHeaders().get(REPEAT) instanceof Number repeat
        && repeat.longValue() >= REPEATS;
  }

  private Message read(org.springframework.amqp.core.Message delivered) {
    Map<String, Object> headers = delivered.getMessageProperties().getHeaders();
    Message job =
        Headers.read(
            name -> headers.get(name) == null ? null : headers.get(name).toString(),
            headers.get(Headers.KEY) == null ? null : headers.get(Headers.KEY).toString(),
            new String(delivered.getBody(), StandardCharsets.UTF_8));
    if (!job.tenantId().toString().equals(tenantInside(job))
        || work.known(Set.of(job.tenantId())).isEmpty()) {
      throw new MessageRefused(Headers.BAD_TENANT, null);
    }
    return job;
  }

  private static String tenantInside(Message job) {
    try {
      return Message.JSON.readTree(job.payload()).path("tenantId").asString("");
    } catch (JacksonException unreadable) {
      throw new MessageRefused("unreadable", unreadable);
    }
  }
}
