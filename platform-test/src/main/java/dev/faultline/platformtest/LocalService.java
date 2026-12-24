package dev.faultline.platformtest;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.images.builder.Transferable;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;

public enum LocalService {
  POSTGRES(postgres(), LocalService::postgresSettings),
  KAFKA(kafka(), LocalService::kafkaSettings),
  REDIS(redis(), LocalService::redisSettings);

  private final GenericContainer<?> container;
  private final Function<GenericContainer<?>, Map<String, String>> settings;

  LocalService(
      GenericContainer<?> container, Function<GenericContainer<?>, Map<String, String>> settings) {
    this.container = container;
    this.settings = settings;
  }

  public GenericContainer<?> container() {
    return container;
  }

  Map<String, String> settings() {
    return settings.apply(container);
  }

  public void pause() {
    container.getDockerClient().pauseContainerCmd(container.getContainerId()).exec();
  }

  public void resume() {
    if (container.getCurrentContainerInfo().getState().getPaused()) {
      container.getDockerClient().unpauseContainerCmd(container.getContainerId()).exec();
    }
  }

  private static final class Passwords {
    static final Map<String, String> DATABASE = databasePasswords();
  }

  private static Map<String, String> databasePasswords() {
    Map<String, String> passwords = new LinkedHashMap<>();
    for (String role : List.of("fault_owner", "fault_app", "fault_relay", "keycloak_owner")) {
      passwords.put("postgres_" + role, UUID.randomUUID().toString());
    }
    return passwords;
  }

  private static GenericContainer<?> postgres() {
    PostgreSQLContainer container =
        new PostgreSQLContainer(PinnedImages.named("POSTGRES", "postgres"))
            .withUsername("postgres")
            .withDatabaseName("postgres")
            .withPassword(UUID.randomUUID().toString())
            .withCopyFileToContainer(
                MountableFile.forHostPath(
                    PinnedImages.REPOSITORY.resolve("deploy/compose/postgres/init.sh")),
                "/docker-entrypoint-initdb.d/init.sh");
    Passwords.DATABASE.forEach(
        (name, password) ->
            container.withCopyToContainer(Transferable.of(password), "/run/secrets/" + name));
    return container;
  }

  private static Map<String, String> postgresSettings(GenericContainer<?> container) {
    Map<String, String> settings = new LinkedHashMap<>(Passwords.DATABASE);
    settings.put("POSTGRES_ADDRESS", container.getHost() + ":" + container.getMappedPort(5432));
    return settings;
  }

  private static final class RedisPassword {
    static final String GATEWAY = UUID.randomUUID().toString();
  }

  private static GenericContainer<?> redis() {
    GenericContainer<?> container =
        new GenericContainer<>(PinnedImages.named("REDIS", "redis"))
            .withCopyFileToContainer(
                MountableFile.forHostPath(
                    PinnedImages.REPOSITORY.resolve("deploy/compose/redis/start.sh")),
                "/start.sh")
            .withCopyToContainer(
                Transferable.of(RedisPassword.GATEWAY), "/run/secrets/redis_gateway")
            .withCopyToContainer(
                Transferable.of(UUID.randomUUID().toString()), "/run/secrets/redis_operator")
            .withCommand("sh", "/start.sh");
    container.setPortBindings(List.of("127.0.0.1::6379"));
    container.addExposedPort(6379);
    return container;
  }

  private static Map<String, String> redisSettings(GenericContainer<?> container) {
    return Map.of(
        "REDIS_ADDRESS",
        container.getHost() + ":" + container.getMappedPort(6379),
        "redis_gateway",
        RedisPassword.GATEWAY);
  }

  private static GenericContainer<?> kafka() {
    KafkaContainer container =
        new KafkaContainer(PinnedImages.named("KAFKA", "apache/kafka"))
            .withEnv("KAFKA_AUTO_CREATE_TOPICS_ENABLE", "false")
            .withEnv("KAFKA_HEAP_OPTS", "-Xms256m -Xmx256m")
            .withStartupAttempts(3);
    container.setPortBindings(List.of("127.0.0.1::9092"));
    return container;
  }

  private static Map<String, String> kafkaSettings(GenericContainer<?> container) {
    return Map.of("KAFKA_ADDRESS", ((KafkaContainer) container).getBootstrapServers());
  }
}
