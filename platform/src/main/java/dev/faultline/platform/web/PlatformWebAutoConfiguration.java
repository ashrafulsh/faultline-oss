package dev.faultline.platform.web;

import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.webmvc.autoconfigure.error.ErrorMvcAutoConfiguration;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

@AutoConfiguration(before = ErrorMvcAutoConfiguration.class)
@Import({ProblemAnswers.class, ErrorPage.class, Moments.class, WholeNumbers.class})
public class PlatformWebAutoConfiguration {

  @Configuration(proxyBeanMethods = false)
  @ConditionalOnClass(name = "org.springframework.dao.DataAccessException")
  @Import(DatabaseProblems.class)
  static class WithDatabase {}
}
