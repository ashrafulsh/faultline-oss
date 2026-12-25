package dev.faultline.platformtest;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.output.ToStringConsumer;
import org.testcontainers.containers.startupcheck.IndefiniteWaitOneShotStartupCheckStrategy;
import org.testcontainers.images.builder.Transferable;
import org.testcontainers.utility.MountableFile;

@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
public abstract class OpenApiContract {

  private static final String CONTRACT = "/contract.yaml";
  private static final String SETTINGS = "/schemathesis.toml";
  private static final String REFUSALS =
      """
      [checks.positive_data_acceptance]
      expected-statuses = ["2xx", "3xx", 401, 403, 404, 409, 412, 422, 429, "5xx"]
      [checks.negative_data_rejection]
      expected-statuses = [400, 401, 403, 404, 405, 406, 409, 412, 415, 422, 428, 429, "5xx"]
      [checks.missing_required_header]
      expected-statuses = [400, 401, 403, 406, 415, 422, 428]
      """;
  private static final String HOST = "host.docker.internal";

  @LocalServerPort private int port;

  @Value("${spring.application.name}")
  private String service;

  protected String[] roles() {
    return new String[] {"noc_supervisor", "network_engineer"};
  }

  @Test
  void answersFollowTheContract() {
    ToStringConsumer output = new ToStringConsumer();
    try (GenericContainer<?> schemathesis = schemathesis(output)) {
      schemathesis.start();
      assertThat(schemathesis.getCurrentContainerInfo().getState().getExitCodeLong())
          .as(output.toUtf8String())
          .isZero();
    } catch (RuntimeException failedRun) {
      throw new AssertionError(output.toUtf8String(), failedRun);
    }
  }

  private GenericContainer<?> schemathesis(ToStringConsumer output) {
    return new GenericContainer<>(PinnedImages.named("SCHEMATHESIS", "schemathesis/schemathesis"))
        .withCopyFileToContainer(
            MountableFile.forHostPath(
                PinnedImages.REPOSITORY.resolve("contracts/openapi/" + service + ".yaml")),
            CONTRACT)
        .withCopyToContainer(Transferable.of(REFUSALS), SETTINGS)
        .withExtraHost(HOST, "host-gateway")
        .withCommand(
            "--config-file=" + SETTINGS,
            "run",
            CONTRACT,
            "--url=http://" + HOST + ":" + port,
            "--checks=all",
            "--header=Authorization: Bearer "
                + TestIdentity.shared().staff(TestIdentity.VELDMARK, roles()),
            "--max-examples=100",
            "--seed=1",
            "--no-color")
        .withLogConsumer(output)
        .withStartupAttempts(1)
        .withStartupTimeout(Duration.ofMinutes(3))
        .withStartupCheckStrategy(new IndefiniteWaitOneShotStartupCheckStrategy());
  }
}
