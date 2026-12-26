package dev.faultline.platform.web;

import dev.faultline.platform.vault.FieldCipher;
import java.time.Clock;
import java.util.function.UnaryOperator;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.webmvc.autoconfigure.WebMvcRegistrations;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerAdapter;

@AutoConfiguration(
    afterName = "dev.faultline.platform.tenancy.TenancyAutoConfiguration",
    beforeName = "org.springframework.boot.webmvc.autoconfigure.WebMvcAutoConfiguration")
@ConditionalOnBean(type = "dev.faultline.platform.tenancy.TenantDirectory")
class WriteRulesAutoConfiguration {

  @Bean
  WebMvcRegistrations writeRules(
      JdbcClient database,
      PlatformTransactionManager transactions,
      Clock clock,
      ObjectProvider<FieldCipher> vault) {
    FieldCipher cipher = vault.getIfAvailable();
    UnaryOperator<byte[]> seal = cipher == null ? UnaryOperator.identity() : cipher::fingerprint;
    WriteRules adapter = new WriteRules(new IdempotentCalls(database, transactions, clock, seal));
    return new WebMvcRegistrations() {
      @Override
      public RequestMappingHandlerAdapter getRequestMappingHandlerAdapter() {
        return adapter;
      }
    };
  }
}
