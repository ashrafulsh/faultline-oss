package dev.faultline.platform.identity;

import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.web.servlet.function.RouterFunction;
import org.springframework.web.servlet.function.RouterFunctions;
import org.springframework.web.servlet.function.ServerResponse;

@SpringBootApplication
class IdentityApplication {

  @Bean
  RouterFunction<ServerResponse> probeRoute() {
    return RouterFunctions.route()
        .GET("/probe/route", request -> ServerResponse.ok().build())
        .build();
  }
}
