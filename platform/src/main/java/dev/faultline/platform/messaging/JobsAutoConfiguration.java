package dev.faultline.platform.messaging;

import dev.faultline.platform.telemetry.Traces;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.context.annotation.Bean;

@AutoConfiguration(
    after = MessagingAutoConfiguration.class,
    afterName = "org.springframework.boot.rabbitmq.autoconfigure.RabbitAutoConfiguration")
@ConditionalOnClass(RabbitTemplate.class)
@ConditionalOnBean({MessageWork.class, RabbitTemplate.class})
class JobsAutoConfiguration {

  @Bean
  Relay rabbitRelay(
      Relay.Connections database,
      RabbitTemplate rabbit,
      MeterRegistry metrics,
      Clock clock,
      Traces traces) {
    rabbit.setUsePublisherConnection(true);
    return Relay.watched(
        "RABBIT",
        database,
        new TracedSender("rabbitmq", new RabbitSender(rabbit), traces),
        metrics,
        clock);
  }

  @Bean
  JobConsumers jobConsumers(
      ObjectProvider<JobConsumer> consumers,
      MessageWork work,
      ConnectionFactory rabbit,
      MeterRegistry metrics) {
    return new JobConsumers(consumers.orderedStream().toList(), work, rabbit, metrics);
  }
}
