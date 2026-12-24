package dev.faultline.platform.identity;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.faultline.platform.tenancy.ProbeServices;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

class UnguardedEndpointIT {

  @RestController
  static class Forgotten {
    @GetMapping("/forgotten")
    String anything() {
      return "";
    }
  }

  @RestController
  static class Undecided {
    @SignedInIsEnough
    @RequiresPermission(Permission.ALARM_ACK)
    @GetMapping("/undecided")
    String anything() {
      return "";
    }
  }

  @ParameterizedTest
  @ValueSource(classes = {Forgotten.class, Undecided.class})
  void endpointThatDoesNotSayWhoMayCallItStopsTheStart(Class<?> controller) {
    assertThatThrownBy(
            () ->
                new SpringApplicationBuilder(IdentityApplication.class, controller)
                    .properties("server.port=0")
                    .initializers(new ProbeServices())
                    .run()
                    .close())
        .hasStackTraceContaining(controller.getSimpleName() + "#anything()");
  }
}
