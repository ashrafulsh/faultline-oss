package dev.faultline.platform.messaging;

import io.micrometer.core.instrument.MeterRegistry;
import java.util.List;
import org.springframework.amqp.core.AcknowledgeMode;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.amqp.rabbit.listener.SimpleMessageListenerContainer;
import org.springframework.context.SmartLifecycle;

final class JobConsumers implements SmartLifecycle, Watched {

  private final List<SimpleMessageListenerContainer> containers;

  JobConsumers(
      List<JobConsumer> consumers,
      MessageWork work,
      ConnectionFactory rabbit,
      MeterRegistry metrics) {
    containers =
        consumers.stream()
            .map(
                consumer -> {
                  SimpleMessageListenerContainer container =
                      new SimpleMessageListenerContainer(rabbit);
                  container.setQueueNames(consumer.queue());
                  container.setAcknowledgeMode(AcknowledgeMode.MANUAL);
                  container.setPrefetchCount(1);
                  container.setMissingQueuesFatal(false);
                  container.setPossibleAuthenticationFailureFatal(false);
                  container.setMessageListener(new JobListener(consumer, work, metrics));
                  container.afterPropertiesSet();
                  return container;
                })
            .toList();
  }

  @Override
  public void start() {
    containers.forEach(SimpleMessageListenerContainer::start);
  }

  @Override
  public void stop() {
    containers.forEach(SimpleMessageListenerContainer::stop);
  }

  @Override
  public boolean areWell() {
    return containers.stream().allMatch(SimpleMessageListenerContainer::isRunning);
  }

  @Override
  public boolean isRunning() {
    return containers.stream().anyMatch(SimpleMessageListenerContainer::isRunning);
  }
}
