package dev.faultline.platform.web;

import java.time.Clock;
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
      JdbcClient database, PlatformTransactionManager transactions, Clock clock) {
    WriteRules adapter = new WriteRules(new IdempotentCalls(database, transactions, clock));
    return new WebMvcRegistrations() {
      @Override
      public RequestMappingHandlerAdapter getRequestMappingHandlerAdapter() {
        return adapter;
      }
    };
  }
}
