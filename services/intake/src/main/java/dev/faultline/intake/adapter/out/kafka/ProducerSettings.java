package dev.faultline.intake.adapter.out.kafka;

import org.springframework.boot.kafka.autoconfigure.DefaultKafkaProducerFactoryCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
class ProducerSettings {

  @Bean
  DefaultKafkaProducerFactoryCustomizer nothingIsSentAfterAReset() {
    return producers -> producers.setPhysicalCloseTimeout(0);
  }
}
