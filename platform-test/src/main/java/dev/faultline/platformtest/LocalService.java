package dev.faultline.platformtest;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.images.builder.Transferable;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;

public enum LocalService {
  POSTGRES(postgres(), LocalService::postgresSettings),
  KAFKA(new LocalKafka(), kafka -> ((LocalKafka) kafka).settings()),
  RABBITMQ(new LocalRabbit(), rabbit -> ((LocalRabbit) rabbit).settings()),
  REDIS(redis(), LocalService::redisSettings);

  private final GenericContainer<?> container;
  private final Function<GenericContainer<?>, Map<String, String>> settings;

  LocalService(
      GenericContainer<?> container, Function<GenericContainer<?>, Map<String, String>> settings) {
    this.container = container;
    container.withStartupAttempts(3);
    this.settings = settings;
  }

  public GenericContainer<?> container() {
    return container;
  }

  public static LocalKafka kafka() {
    return (LocalKafka) KAFKA.container;
  }

  public static LocalRabbit rabbit() {
    return (LocalRabbit) RABBITMQ.container;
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
    for (String role :
        List.of(
            "inventory_owner",
            "inventory_app",
            "inventory_relay",
            "inventory_seal",
            "fault_owner",
            "fault_app",
            "fault_relay",
            "fault_seal",
            "intake_owner",
            "intake_app",
            "intake_relay",
            "intake_seal",
            "intake_platform",
            "intake_registry",
            "keycloak_owner")) {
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
            .withCommand("postgres", "-c", "fsync=off", "-c", "max_connections=300")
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
    static final String INVENTORY = UUID.randomUUID().toString();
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
                Transferable.of(RedisPassword.INVENTORY), "/run/secrets/redis_inventory")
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
        RedisPassword.GATEWAY,
        "redis_inventory",
        RedisPassword.INVENTORY);
  }
}
