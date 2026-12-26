package dev.faultline.platform.vault;

import dev.faultline.platform.tenancy.TenantDirectory;
import java.time.Clock;
import java.time.Duration;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Map;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@AutoConfiguration(afterName = "dev.faultline.platform.tenancy.TenancyAutoConfiguration")
@ConditionalOnClass(JdbcClient.class)
@ConditionalOnProperty("faultline.vault.key")
class VaultAutoConfiguration {

  @Bean
  FieldCipher fieldCipher(@Value("${faultline.vault.key}") int newest, Environment environment) {
    Map<Integer, byte[]> keys = new HashMap<>();
    for (int number = 1; number <= newest; number++) {
      String key = environment.getProperty("kek-" + number);
      if (key != null) {
        keys.put(number, bytes(number, key.strip()));
      }
    }
    return new FieldCipher(keys, newest);
  }

  private static byte[] bytes(int number, String key) {
    if (!key.matches("[0-9a-fA-F]{64}")) {
      throw new IllegalStateException("the key file kek-" + number + " needs 64 hex digits");
    }
    return HexFormat.of().parseHex(key);
  }

  @Bean
  Rewrap rewrap(
      JdbcClient database,
      PlatformTransactionManager transactions,
      TenantDirectory tenants,
      FieldCipher cipher,
      VaultColumns columns) {
    Rewrap rewrap =
        new Rewrap(database, new TransactionTemplate(transactions), tenants, cipher, columns);
    rewrap.requireKeys();
    return rewrap;
  }

  @Bean(defaultCandidate = false)
  ThreadPoolTaskScheduler vaultScheduler() {
    ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
    scheduler.setThreadNamePrefix("vault-");
    scheduler.setDaemon(true);
    return scheduler;
  }

  @Bean
  ApplicationListener<ApplicationReadyEvent> movesToTheNewestKeyEveryHour(
      Rewrap rewrap, @Qualifier("vaultScheduler") ThreadPoolTaskScheduler scheduler, Clock clock) {
    return started ->
        scheduler.scheduleWithFixedDelay(
            rewrap::all, clock.instant().plus(Duration.ofSeconds(10)), Duration.ofHours(1));
  }
}
