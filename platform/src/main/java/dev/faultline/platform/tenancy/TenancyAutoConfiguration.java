package dev.faultline.platform.tenancy;

import javax.sql.DataSource;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.jdbc.autoconfigure.DataSourceTransactionManagerAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.JdbcClientAutoConfiguration;
import org.springframework.boot.sql.init.dependency.DependsOnDatabaseInitialization;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.simple.JdbcClient;

@AutoConfiguration(
    after = JdbcClientAutoConfiguration.class,
    before = DataSourceTransactionManagerAutoConfiguration.class)
@ConditionalOnClass({DataSource.class, JdbcClient.class, JdbcClientAutoConfiguration.class})
@EnableConfigurationProperties(TenancySettings.class)
class TenancyAutoConfiguration {

  @Bean
  TenantTransactionManager transactionManager(DataSource dataSource) {
    return new TenantTransactionManager(dataSource);
  }

  @Bean
  TenantSwitch tenantSwitch(JdbcClient database) {
    return new TenantSwitch(database);
  }

  @Bean
  @DependsOnDatabaseInitialization
  TenantDirectory tenantDirectory(JdbcClient database, TenancySettings settings) {
    new TenantTables(database).requireProtection();
    TenantDirectory directory = new TenantDirectory(database);
    directory.keep(settings.tenants());
    return directory;
  }
}
