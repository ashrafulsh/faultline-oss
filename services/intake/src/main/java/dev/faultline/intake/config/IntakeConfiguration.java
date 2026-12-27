package dev.faultline.intake.config;

import dev.faultline.intake.application.LossReport;
import java.time.Clock;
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
}
