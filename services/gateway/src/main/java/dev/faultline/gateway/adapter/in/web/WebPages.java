package dev.faultline.gateway.adapter.in.web;

import static org.springframework.web.servlet.function.RequestPredicates.methods;
import static org.springframework.web.servlet.function.RequestPredicates.path;

import java.time.Duration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import org.springframework.web.servlet.function.RequestPredicate;
import org.springframework.web.servlet.function.RouterFunction;
import org.springframework.web.servlet.function.RouterFunctions;
import org.springframework.web.servlet.function.ServerResponse;

@Configuration(proxyBeanMethods = false)
class WebPages implements WebMvcConfigurer {

  private static final ClassPathResource PAGE = new ClassPathResource("static/index.html");
  private static final RequestPredicate READ = methods(HttpMethod.GET, HttpMethod.HEAD);
  private static final RequestPredicate PAGES =
      path("/")
          .or(path("/events"))
          .or(path("/events/"))
          .or(path("/admin/access"))
          .or(path("/admin/tenants"))
          .or(path("/admin/settings"))
          .or(path("/admin/audit"))
          .or(path("/sign-in/failed"))
          .or(path("/sign-in/ended"));
  private static final RequestPredicate NO_PAGE =
      path("/api/**")
          .or(path("/internal/**"))
          .or(path("/actuator/**"))
          .or(path("/assets/**"))
          .or(path("/login"))
          .or(path("/error"))
          .or(path("/index.html"))
          .or(path("/favicon.svg"));

  @Override
  public void addResourceHandlers(ResourceHandlerRegistry resources) {
    resources
        .addResourceHandler("/assets/**")
        .addResourceLocations("classpath:/static/assets/")
        .setCacheControl(CacheControl.maxAge(Duration.ofDays(365)).cachePublic().immutable());
  }

  @Bean
  @Order(Ordered.LOWEST_PRECEDENCE)
  RouterFunction<ServerResponse> pages() {
    return RouterFunctions.route()
        .route(READ.and(PAGES), request -> page(HttpStatus.OK))
        .route(READ.and(path("/sign-in/away")), request -> page(HttpStatus.SERVICE_UNAVAILABLE))
        .route(READ.and(path("/sign-in/limited")), request -> page(HttpStatus.TOO_MANY_REQUESTS))
        .route(READ.and(NO_PAGE.negate()), request -> page(HttpStatus.NOT_FOUND))
        .build();
  }

  private static ServerResponse page(HttpStatus status) {
    return ServerResponse.status(status)
        .contentType(MediaType.TEXT_HTML)
        .cacheControl(CacheControl.noCache())
        .body(PAGE);
  }
}
