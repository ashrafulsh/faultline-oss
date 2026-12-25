package dev.faultline.platform.messaging;

import dev.faultline.platform.audit.Audit;
import java.time.Clock;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.context.annotation.Bean;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.security.oauth2.server.resource.web.authentication.BearerTokenAuthenticationFilter;

@AutoConfiguration(
    afterName = "org.springframework.boot.kafka.autoconfigure.KafkaAutoConfiguration")
@ConditionalOnClass({KafkaTemplate.class, BearerTokenAuthenticationFilter.class})
class ReplayAutoConfiguration {

  @Bean
  DeadLetterReplay deadLetterReplay(
      @Value("${spring.application.name}") String service,
      ConsumerFactory<String, String> readers,
      KafkaTemplate<String, String> kafka,
      Clock clock,
      ObjectProvider<Audit> audit) {
    return new DeadLetterReplay(service, readers, kafka, clock, audit::getIfAvailable);
  }
}
