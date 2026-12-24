package dev.faultline.fault.config;

import java.time.Duration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.listener.CommonErrorHandler;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.util.backoff.FixedBackOff;

@Configuration(proxyBeanMethods = false)
class FaultConfiguration {

  private static final long BETWEEN_TRIES = Duration.ofSeconds(1).toMillis();

  @Bean
  CommonErrorHandler triesAgainUntilTheDatabaseIsBack() {
    return new DefaultErrorHandler(
        new FixedBackOff(BETWEEN_TRIES, FixedBackOff.UNLIMITED_ATTEMPTS));
  }
}
