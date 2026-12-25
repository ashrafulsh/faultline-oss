package dev.faultline.platform.messaging;

import java.time.Clock;
import java.time.Duration;
import java.util.Collection;
import java.util.List;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.common.TopicPartition;
import org.springframework.context.SmartLifecycle;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.listener.BatchAcknowledgingConsumerAwareMessageListener;
import org.springframework.kafka.listener.ConsumerAwareRebalanceListener;
import org.springframework.kafka.listener.ContainerProperties;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.listener.KafkaMessageListenerContainer;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.util.backoff.FixedBackOff;

final class EventConsumers implements SmartLifecycle, Watched {

  private static final long BETWEEN_POLLS_MS = 250;
  private static final long AFTER_A_FAULT_MS = 1_000;
  private static final Duration AFTER_A_REFUSAL = Duration.ofSeconds(10);

  private final List<KafkaMessageListenerContainer<String, String>> containers;

  EventConsumers(
      List<EventConsumer> consumers,
      MessageWork work,
      DeadLetterTopics dead,
      ConsumerFactory<String, String> kafka,
      TaskScheduler scheduler,
      Clock clock) {
    containers =
        consumers.stream()
            .map(
                consumer ->
                    container(
                        consumer, new PollListener(consumer, work, dead), kafka, scheduler, clock))
            .toList();
  }

  private static KafkaMessageListenerContainer<String, String> container(
      EventConsumer consumer,
      PollListener listener,
      ConsumerFactory<String, String> kafka,
      TaskScheduler scheduler,
      Clock clock) {
    ContainerProperties properties = new ContainerProperties(consumer.topic());
    properties.setGroupId(consumer.group());
    properties.setAckMode(ContainerProperties.AckMode.MANUAL);
    properties.setPollTimeout(BETWEEN_POLLS_MS);
    properties.setMissingTopicsFatal(false);
    properties.setAuthExceptionRetryInterval(AFTER_A_REFUSAL);
    properties.setConsumerRebalanceListener(
        new ConsumerAwareRebalanceListener() {
          @Override
          public void onPartitionsRevokedBeforeCommit(
              Consumer<?, ?> client, Collection<TopicPartition> partitions) {
            listener.forget(partitions);
          }
        });
    KafkaMessageListenerContainer<String, String> container =
        new KafkaMessageListenerContainer<>(kafka, properties);
    container.setBeanName(consumer.group());
    container.setCommonErrorHandler(
        new DefaultErrorHandler(
            new FixedBackOff(AFTER_A_FAULT_MS, FixedBackOff.UNLIMITED_ATTEMPTS)));
    container.setupMessageListener(
        (BatchAcknowledgingConsumerAwareMessageListener<String, String>)
            (poll, acknowledgment, client) ->
                listener.handle(
                    poll,
                    client,
                    (partition, delay) -> {
                      container.pausePartition(partition);
                      scheduler.schedule(
                          () -> container.resumePartition(partition), clock.instant().plus(delay));
                    }));
    return container;
  }

  @Override
  public void start() {
    containers.forEach(KafkaMessageListenerContainer::start);
  }

  @Override
  public void stop() {
    containers.forEach(KafkaMessageListenerContainer::stop);
  }

  @Override
  public boolean areWell() {
    return containers.stream().allMatch(KafkaMessageListenerContainer::isRunning);
  }

  @Override
  public boolean isRunning() {
    return containers.stream().anyMatch(KafkaMessageListenerContainer::isRunning);
  }
}
