package dev.faultline.platform.audit;

import com.zaxxer.hikari.HikariDataSource;
import dev.faultline.platform.telemetry.Lag;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.security.oauth2.server.resource.web.authentication.BearerTokenAuthenticationFilter;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@AutoConfiguration(afterName = "dev.faultline.platform.tenancy.TenancyAutoConfiguration")
@ConditionalOnClass({JdbcClient.class, BearerTokenAuthenticationFilter.class})
@ConditionalOnBean(type = "dev.faultline.platform.tenancy.TenantDirectory")
class AuditAutoConfiguration {

  private static final Duration BETWEEN_SEALS = Duration.ofSeconds(1);
  private static final Duration BETWEEN_MEASUREMENTS = Duration.ofSeconds(15);
  private static final Duration BETWEEN_HEADS = Duration.ofHours(1);

  @Bean
  Audit audit(JdbcClient database, PlatformTransactionManager transactions, Clock clock) {
    return new Audit(database, new TransactionTemplate(transactions), clock);
  }

  @Bean
  AuditController auditController(
      JdbcClient database, PlatformTransactionManager transactions, Clock clock) {
    return new AuditController(
        new AuditEntries(database, new TransactionTemplate(transactions), clock));
  }

  @Bean(defaultCandidate = false, destroyMethod = "close")
  HikariDataSource sealingDatabase(
      @Value("${spring.application.name}") String service,
      @Value("${spring.datasource.url}") String url,
      @Value("${faultline.seal.password}") String password) {
    HikariDataSource login = new HikariDataSource();
    login.setJdbcUrl(url);
    login.setUsername(service + "_seal");
    login.setPassword(password);
    login.setPoolName("audit-sealer");
    login.setMaximumPoolSize(1);
    login.setConnectionTimeout(2_000);
    login.setValidationTimeout(1_000);
    login.addDataSourceProperty("connectTimeout", "2");
    login.addDataSourceProperty("socketTimeout", "5");
    login.addDataSourceProperty("logServerErrorDetail", "false");
    return login;
  }

  @Bean(defaultCandidate = false)
  ThreadPoolTaskScheduler sealingScheduler() {
    ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
    scheduler.setThreadNamePrefix("audit-sealer-");
    scheduler.setDaemon(true);
    return scheduler;
  }

  @Bean
  Sealer sealer(@Qualifier("sealingDatabase") DataSource database) {
    return new Sealer(
        JdbcClient.create(database), new TransactionTemplate(new JdbcTransactionManager(database)));
  }

  @Bean
  ApplicationListener<ApplicationReadyEvent> sealsEverySecond(
      Sealer sealer,
      @Qualifier("sealingScheduler") ThreadPoolTaskScheduler scheduler,
      MeterRegistry metrics,
      Clock clock) {
    Lag oldest = Lag.shown(metrics, "faultline.audit.unsealed.seconds", List.of(), clock);
    return started -> {
      scheduler.scheduleWithFixedDelay(() -> sealer.measure(oldest, clock), BETWEEN_MEASUREMENTS);
      scheduler.scheduleWithFixedDelay(sealer::sealAll, BETWEEN_SEALS);
      scheduler.scheduleWithFixedDelay(sealer::logHeads, BETWEEN_HEADS);
    };
  }
}
