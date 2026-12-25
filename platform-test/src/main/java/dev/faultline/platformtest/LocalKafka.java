package dev.faultline.platformtest;

import com.github.dockerjava.api.command.InspectContainerResponse;
import dev.faultline.brokers.KafkaSetup;
import dev.faultline.brokers.TopicList;
import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.stream.Collectors;
import org.apache.kafka.clients.CommonClientConfigs;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.common.config.SaslConfigs;
import org.apache.kafka.common.serialization.StringSerializer;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.images.builder.Transferable;
import org.testcontainers.utility.MountableFile;

public final class LocalKafka extends GenericContainer<LocalKafka> {

  private static final int PORT = 21111;
  private static final String ADMIN = "admin";
  private static final Map<String, String> PASSWORDS =
      List.of("intake", "inventory", "fault", ADMIN).stream()
          .collect(Collectors.toMap(name -> name, name -> UUID.randomUUID().toString()));

  LocalKafka() {
    super(PinnedImages.named("KAFKA", "apache/kafka"));
    withCopyFileToContainer(
        MountableFile.forHostPath(PinnedImages.REPOSITORY.resolve("deploy/compose/kafka/start.sh")),
        "/start.sh");
    withEnv("KAFKA_HEAP_OPTS", "-Xms256m -Xmx256m");
    withEnv("KAFKA_SUPER_USERS", "User:ANONYMOUS;User:" + ADMIN);
    withCreateContainerCmdModifier(create -> create.withEntrypoint("bash", "-c"));
    setCommandParts(
        new String[] {
          "until [ -f /port ]; do sleep 0.1; done; HOST_PORT=$(cat /port) exec bash /start.sh"
        });
    waitingFor(Wait.forLogMessage(".*Transitioning from RECOVERY to RUNNING.*", 1));
    setPortBindings(List.of("127.0.0.1::" + PORT));
    addExposedPort(PORT);
  }

  @Override
  protected void containerIsStarting(InspectContainerResponse created) {
    copyFileToContainer(Transferable.of(String.valueOf(getMappedPort(PORT))), "/port");
  }

  @Override
  protected void containerIsStarted(InspectContainerResponse started) {
    try {
      makeTheAdmin();
    } catch (IOException | InterruptedException broken) {
      throw new IllegalStateException(broken);
    }
    setUp();
  }

  public String setUp() {
    try (Admin admin = admin()) {
      return new KafkaSetup(admin).apply(topics(), PASSWORDS);
    } catch (ExecutionException | InterruptedException broken) {
      throw new IllegalStateException(broken);
    }
  }

  private void makeTheAdmin() throws IOException, InterruptedException {
    ExecResult made =
        execInContainer(
            "/opt/kafka/bin/kafka-configs.sh",
            "--bootstrap-server",
            "127.0.0.1:9094",
            "--alter",
            "--entity-type",
            "users",
            "--entity-name",
            ADMIN,
            "--add-config",
            "SCRAM-SHA-512=[password=" + PASSWORDS.get(ADMIN) + "]");
    if (made.getExitCode() != 0) {
      throw new IllegalStateException(made.getStderr());
    }
  }

  public static TopicList topics() {
    InputStream ofTheTests = LocalKafka.class.getResourceAsStream("/test-topics.yaml");
    return ofTheTests == null
        ? TopicList.ofTheProduct()
        : TopicList.ofTheProduct().and(TopicList.read(ofTheTests));
  }

  public Admin admin() {
    return Admin.create(loginOf(ADMIN));
  }

  public Map<String, Object> loginOf(String service) {
    return loginOf(service, PASSWORDS.get(service));
  }

  public Map<String, Object> loginOf(String user, String password) {
    return Map.of(
        CommonClientConfigs.BOOTSTRAP_SERVERS_CONFIG,
        address(),
        CommonClientConfigs.SECURITY_PROTOCOL_CONFIG,
        "SASL_PLAINTEXT",
        SaslConfigs.SASL_MECHANISM,
        "SCRAM-SHA-512",
        SaslConfigs.SASL_JAAS_CONFIG,
        "org.apache.kafka.common.security.scram.ScramLoginModule required username=\"%s\" password=\"%s\";"
            .formatted(user, password));
  }

  public KafkaProducer<String, String> producerOf(String service) {
    return new KafkaProducer<>(loginOf(service), new StringSerializer(), new StringSerializer());
  }

  Map<String, String> settings() {
    return Map.of(
        "KAFKA_ADDRESS",
        address(),
        "kafka_intake",
        PASSWORDS.get("intake"),
        "kafka_inventory",
        PASSWORDS.get("inventory"),
        "kafka_fault",
        PASSWORDS.get("fault"));
  }

  public String address() {
    return getHost() + ":" + getMappedPort(PORT);
  }
}
