package dev.faultline.platform.telemetry;

import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@SpringBootApplication(
    exclude = DataSourceAutoConfiguration.class,
    excludeName = {
      "dev.faultline.platform.identity.IdentityAutoConfiguration",
      "dev.faultline.platform.tenancy.TenancyAutoConfiguration",
      "org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration",
      "org.springframework.boot.security.autoconfigure.actuate.web.servlet.ManagementWebSecurityAutoConfiguration",
      "org.springframework.boot.security.autoconfigure.web.servlet.ServletWebSecurityAutoConfiguration",
      "org.springframework.boot.security.oauth2.server.resource.autoconfigure.web.OAuth2ResourceServerWebSecurityAutoConfiguration"
    })
class TelemetryApplication {

  private static final Logger LOG = LoggerFactory.getLogger(TelemetryApplication.class);

  @RestController
  static class Doors {

    @GetMapping("/doors/{name}")
    String trace(@PathVariable String name) {
      return MDC.get("traceId");
    }

    @GetMapping("/refusals/{name}")
    String refuse(@PathVariable String name) {
      throw new ResponseStatusException(HttpStatus.CONFLICT, "taken");
    }

    @GetMapping("/outages/{name}")
    ResponseEntity<String> report(@PathVariable String name) {
      return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body("away");
    }

    @GetMapping("/strangers/{name}")
    String turnAway(@PathVariable String name) {
      throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
    }

    @GetMapping("/stories/{length}")
    void tell(@PathVariable int length) {
      LOG.atInfo()
          .addKeyValue("event", "story.told")
          .log("begin {} end", "password=1 ".repeat(length));
    }

    @GetMapping("/failures/{name}")
    String fail(@PathVariable String name) {
      throw new IllegalStateException("no way in with password=" + name);
    }

    @PostMapping("/logins")
    void logIn(@RequestBody Map<String, Object> login) {
      LOG.atInfo()
          .addKeyValue("event", "login.tried")
          .addKeyValue("community", login.get("community"))
          .log("tried {}\nand {}", login, "{\"msg\":\"forged\"}");
    }
  }
}
