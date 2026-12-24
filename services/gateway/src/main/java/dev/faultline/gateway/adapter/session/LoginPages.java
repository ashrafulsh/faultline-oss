package dev.faultline.gateway.adapter.session;

import io.micrometer.core.instrument.MeterRegistry;
import java.net.URI;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
class LoginPages {

  static final String METRIC = "faultline.login";

  private final MeterRegistry metrics;

  LoginPages(MeterRegistry metrics) {
    this.metrics = metrics;
  }

  @GetMapping(LoginStart.PATH)
  ResponseEntity<Void> keycloakIsAway(
      @RequestParam(name = LoginStart.RETURN_TO, required = false) @Nullable String returnTo) {
    metrics.counter(METRIC, "result", "away").increment();
    return ResponseEntity.status(HttpStatus.FOUND)
        .location(URI.create(LoginStart.page("away", returnTo)))
        .build();
  }
}
