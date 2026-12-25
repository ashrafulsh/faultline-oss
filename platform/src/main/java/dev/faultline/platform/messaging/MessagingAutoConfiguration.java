package dev.faultline.platform.messaging;

import dev.faultline.platform.telemetry.Traces;
import dev.faultline.platform.tenancy.TenantDirectory;
import io.micrometer.core.instrument.MeterRegistry;
import java.sql.DriverManager;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.context.ApplicationListener;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.DefaultTransactionIdSuffixStrategy;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.core.ProducerFactory;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.transaction.support.TransactionTemplate;

@AutoConfiguration(
    afterName = {
      "dev.faultline.platform.tenancy.TenancyAutoConfiguration",
      "org.springframework.boot.kafka.autoconfigure.KafkaAutoConfiguration"
    })
@ConditionalOnClass(KafkaTemplate.class)
@ConditionalOnBean(TenantDirectory.class)
class MessagingAutoConfiguration {

  @Bean
  Outbox outbox(JdbcTemplate database, Clock clock, Traces traces) {
    return new Outbox(database, clock, traces);
  }

  @Bean
  Inbox inbox(JdbcClient database, Clock clock) {
    return new Inbox(database, clock);
  }

  @Bean
  MessageWork messageWork(
      Inbox inbox,
      TransactionTemplate transaction,
      TenantDirectory tenants,
      MeterRegistry metrics,
      Traces traces) {
    return new MessageWork(inbox, transaction, tenants, metrics, traces);
  }

  @Bean
  Relay.Connections relayConnections(
      @Value("${spring.application.name}") String service,
      @Value("${spring.datasource.url}") String url,
      @Value("${faultline.relay.password}") String password) {
    Properties login = new Properties();
    login.putAll(
        Map.of(
            "user", service + "_relay",
            "password", password,
            "connectTimeout", "2",
            "socketTimeout", "5",
            "logServerErrorDetail", "false",
            "ApplicationName", "outbox-relay"));
    return () -> DriverManager.getConnection(url, login);
  }

  @Bean
  Relay kafkaRelay(
      @Value("${spring.application.name}") String service,
      Relay.Connections database,
      ProducerFactory<String, String> producers,
      MeterRegistry metrics,
      Clock clock,
      Traces traces) {
    DefaultKafkaProducerFactory<String, String> transactional =
        new DefaultKafkaProducerFactory<>(producers.getConfigurationProperties());
    transactional.setTransactionIdPrefix(service + "-relay-");
    transactional.setTransactionIdSuffixStrategy(new DefaultTransactionIdSuffixStrategy(1));
    return Relay.watched(
        "KAFKA",
        database,
        new TracedSender("kafka", new KafkaSender(new KafkaTemplate<>(transactional)), traces),
        metrics,
        clock);
  }

  @Bean
  Relays relays(ObjectProvider<Relay> relays) {
    return new Relays(relays.stream().toList());
  }

  @Bean(defaultCandidate = false)
  ThreadPoolTaskScheduler messagingScheduler() {
    ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
    scheduler.setThreadNamePrefix("messaging-");
    scheduler.setDaemon(true);
    scheduler.setPoolSize(2);
    return scheduler;
  }

  @Bean
  TenantListener tenantListener(
      @Value("${spring.application.name}") String service, TenantDirectory tenants) {
    return new TenantListener(service, tenants);
  }

  @Bean
  EventConsumers eventConsumers(
      ObjectProvider<EventConsumer> consumers,
      MessageWork work,
      KafkaTemplate<String, String> kafka,
      ConsumerFactory<String, String> readers,
      MeterRegistry metrics,
      @Qualifier("messagingScheduler") ThreadPoolTaskScheduler scheduler,
      Clock clock) {
    List<EventConsumer> all = consumers.orderedStream().toList();
    all.forEach(consumer -> DeadLetterTopics.counter(metrics, consumer.topic(), consumer.group()));
    return new EventConsumers(
        all, work, new DeadLetterTopics(kafka, metrics), readers, scheduler, clock);
  }

  @Bean
  HealthIndicator messagingHealthIndicator(ObjectProvider<Watched> parts) {
    return () -> (parts.stream().allMatch(Watched::areWell) ? Health.up() : Health.down()).build();
  }

  @Bean
  ApplicationListener<ApplicationReadyEvent> tidiesUp(
      JdbcClient database,
      TransactionTemplate transaction,
      TenantDirectory tenants,
      @Qualifier("messagingScheduler") ThreadPoolTaskScheduler scheduler,
      Clock clock) {
    Housekeeping housekeeping = new Housekeeping(database, transaction, tenants, clock);
    return started ->
        scheduler.scheduleWithFixedDelay(
            housekeeping::tidy, clock.instant().plus(Duration.ofMinutes(2)), Duration.ofHours(1));
  }
}
