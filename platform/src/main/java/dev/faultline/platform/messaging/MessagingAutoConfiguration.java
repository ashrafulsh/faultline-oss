package dev.faultline.platform.messaging;

import dev.faultline.platform.tenancy.TenantDirectory;
import io.micrometer.core.instrument.MeterRegistry;
import java.sql.DriverManager;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicReference;
import org.apache.kafka.clients.admin.NewTopic;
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
import org.springframework.kafka.core.KafkaAdmin;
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

  private static final String KAFKA = "KAFKA";

  @Bean
  Outbox outbox(JdbcTemplate database, Clock clock) {
    return new Outbox(database, clock);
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
      MeterRegistry metrics) {
    return new MessageWork(inbox, transaction, tenants, metrics);
  }

  @Bean
  Relays relays(
      @Value("${spring.application.name}") String service,
      @Value("${spring.datasource.url}") String url,
      @Value("${faultline.relay.password}") String password,
      ProducerFactory<String, String> producers,
      MeterRegistry metrics,
      Clock clock) {
    Properties login = new Properties();
    login.putAll(
        Map.of(
            "user", service + "_relay",
            "password", password,
            "connectTimeout", "2",
            "socketTimeout", "5",
            "ApplicationName", "outbox-relay"));
    AtomicReference<Duration> lag = new AtomicReference<>(Duration.ZERO);
    metrics.gauge("faultline.outbox.lag.seconds", lag, age -> age.get().toMillis() / 1000.0);
    DefaultKafkaProducerFactory<String, String> transactional =
        new DefaultKafkaProducerFactory<>(producers.getConfigurationProperties());
    transactional.setTransactionIdPrefix(service + "-relay-");
    transactional.setTransactionIdSuffixStrategy(new DefaultTransactionIdSuffixStrategy(1));
    return new Relays(
        List.of(
            new Relay(
                KAFKA,
                () -> DriverManager.getConnection(url, login),
                new KafkaSender(new KafkaTemplate<>(transactional)),
                clock,
                lag::set)));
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
  EventConsumers eventConsumers(
      ObjectProvider<EventConsumer> consumers,
      MessageWork work,
      KafkaTemplate<String, String> kafka,
      KafkaAdmin topics,
      ConsumerFactory<String, String> readers,
      MeterRegistry metrics,
      @Qualifier("messagingScheduler") ThreadPoolTaskScheduler scheduler,
      Clock clock) {
    return new EventConsumers(
        consumers.orderedStream().toList(),
        work,
        new DeadLetterTopics(kafka, topics, metrics),
        readers,
        scheduler,
        clock);
  }

  @Bean
  HealthIndicator messagingHealthIndicator(Relays relays, EventConsumers consumers) {
    return () -> (relays.areWell() && consumers.areWell() ? Health.up() : Health.down()).build();
  }

  @Bean
  KafkaAdmin.NewTopics deadLetters(ObjectProvider<EventConsumer> consumers) {
    return new KafkaAdmin.NewTopics(
        consumers.orderedStream().map(DeadLetterTopics::topicOf).toArray(NewTopic[]::new));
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
