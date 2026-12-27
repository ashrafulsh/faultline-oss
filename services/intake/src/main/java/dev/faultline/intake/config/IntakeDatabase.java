package dev.faultline.intake.config;

import com.zaxxer.hikari.HikariDataSource;
import dev.faultline.platform.tenancy.ExtraLogin;
import dev.faultline.platform.vault.VaultColumns;
import dev.faultline.platform.vault.VaultColumns.Column;
import java.util.List;
import org.springframework.beans.factory.BeanFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.support.JdbcTransactionManager;

@Configuration(proxyBeanMethods = false)
class IntakeDatabase {

  @Bean
  VaultColumns vaultColumns() {
    return new VaultColumns(
        List.of(
            new Column("credential_profile", "auth_secret_enc"),
            new Column("credential_profile", "priv_secret_enc"),
            new Column("credential_profile", "next_auth_secret_enc"),
            new Column("credential_profile", "next_priv_secret_enc"),
            new Column("engine_key", "auth_key_enc"),
            new Column("engine_key", "priv_key_enc")));
  }

  @Bean(defaultCandidate = false, destroyMethod = "close")
  HikariDataSource platformDatabase(
      @Value("${spring.datasource.url}") String url,
      @Value("${postgres_intake_platform}") String password) {
    HikariDataSource login = ExtraLogin.of(url, "intake_platform", password, "platform-reader", 2);
    login.setMinimumIdle(0);
    return login;
  }

  @Bean(defaultCandidate = false, destroyMethod = "close")
  HikariDataSource registryDatabase(
      @Value("${spring.datasource.url}") String url,
      @Value("${postgres_intake_registry}") String password) {
    HikariDataSource login = ExtraLogin.of(url, "intake_registry", password, "registry-reader", 1);
    login.setMinimumIdle(0);
    return login;
  }

  @Bean(defaultCandidate = false)
  JdbcTransactionManager registryTransactions(BeanFactory beans) {
    return ExtraLogin.transactions(beans, "registryDatabase");
  }

  @Bean(defaultCandidate = false)
  JdbcTransactionManager platformTransactions(BeanFactory beans) {
    return ExtraLogin.transactions(beans, "platformDatabase");
  }
}
