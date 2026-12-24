package dev.faultline.intake.config;

import dev.faultline.intake.application.EventPublisher;
import dev.faultline.intake.application.LossReport;
import dev.faultline.intake.application.SyslogIntake;
import java.time.Clock;
import java.time.Duration;
import java.util.UUID;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.common.config.TopicConfig;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.scheduling.annotation.EnableScheduling;

@EnableScheduling
@Configuration(proxyBeanMethods = false)
class IntakeConfiguration {

  @Bean
  LossReport lossReport(Clock clock) {
    return new LossReport(clock);
  }

  @Bean
  SyslogIntake syslogIntake(
      EventPublisher publisher, @Value("${faultline.dev-tenant}") UUID tenant, Clock clock) {
    return new SyslogIntake(publisher, tenant, clock);
  }

  @Bean
  NewTopic rawEvents() {
    return TopicBuilder.name("intake.raw-event.v1")
        .partitions(12)
        .replicas(1)
        .config(TopicConfig.RETENTION_MS_CONFIG, String.valueOf(Duration.ofDays(3).toMillis()))
        .config(TopicConfig.SEGMENT_MS_CONFIG, String.valueOf(Duration.ofDays(1).toMillis()))
        .build();
  }
}
