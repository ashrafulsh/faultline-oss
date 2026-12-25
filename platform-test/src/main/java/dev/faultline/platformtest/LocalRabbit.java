package dev.faultline.platformtest;

import com.github.dockerjava.api.command.InspectContainerResponse;
import dev.faultline.brokers.QueueList;
import dev.faultline.brokers.RabbitDefinitions;
import java.io.IOException;
import java.io.InputStream;
import java.time.Duration;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.images.builder.Transferable;
import org.testcontainers.utility.MountableFile;

public final class LocalRabbit extends GenericContainer<LocalRabbit> {

  public static final String ADMIN = "admin";
  private static final int PORT = 5672;
  private static final Map<String, String> PASSWORDS =
      List.of("intake", "inventory", "fault").stream()
          .collect(Collectors.toMap(name -> name, name -> UUID.randomUUID().toString()));

  LocalRabbit() {
    super(PinnedImages.named("RABBITMQ", "rabbitmq"));
    withCopyFileToContainer(
        MountableFile.forHostPath(
            PinnedImages.REPOSITORY.resolve("deploy/compose/rabbitmq/faultline.conf")),
        "/etc/rabbitmq/conf.d/20-faultline.conf");
    withCopyToContainer(
        Transferable.of(
            RabbitDefinitions.of(
                queues(), PASSWORDS, Duration.ofMillis(100), Duration.ofMillis(400))),
        "/run/secrets/rabbitmq_definitions");
    withCopyToContainer(
        Transferable.of("[{rabbit, [{dead_letter_worker_publisher_confirm_timeout, 5000}]}].\n"),
        "/etc/rabbitmq/advanced.config");
    waitingFor(Wait.forLogMessage(".*Server startup complete.*", 1));
    setPortBindings(List.of("127.0.0.1::" + PORT));
    addExposedPort(PORT);
  }

  @Override
  protected void containerIsStarted(InspectContainerResponse started) {
    control("add_user", ADMIN, ADMIN);
    control("set_permissions", "-p", "faultline", ADMIN, ".*", ".*", ".*");
  }

  public static QueueList queues() {
    InputStream ofTheTests = LocalRabbit.class.getResourceAsStream("/test-queues.yaml");
    return ofTheTests == null
        ? QueueList.ofTheProduct()
        : QueueList.ofTheProduct().and(QueueList.read(ofTheTests));
  }

  public String control(String... command) {
    try {
      ExecResult result =
          execInContainer(
              Stream.concat(Stream.of("rabbitmqctl", "-q"), Arrays.stream(command))
                  .toArray(String[]::new));
      if (result.getExitCode() != 0) {
        throw new IllegalStateException(result.getStderr());
      }
      return result.getStdout();
    } catch (IOException | InterruptedException broken) {
      throw new IllegalStateException(broken);
    }
  }

  public String passwordOf(String service) {
    return PASSWORDS.getOrDefault(service, service);
  }

  public String address() {
    return getHost() + ":" + getMappedPort(PORT);
  }

  Map<String, String> settings() {
    Map<String, String> settings = new LinkedHashMap<>();
    settings.put("RABBITMQ_ADDRESS", address());
    PASSWORDS.forEach((service, password) -> settings.put("rabbitmq_" + service, password));
    return settings;
  }
}
