package dev.faultline.intake.config;

import dev.faultline.intake.application.EventPublisher;
import dev.faultline.intake.application.LossReport;
import dev.faultline.intake.application.SyslogIntake;
import java.time.Clock;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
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
}
