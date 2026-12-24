package dev.faultline.platformtest;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.channels.ServerSocketChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.MountableFile;

public final class LocalKeycloak {

  public static final String GATEWAY_SECRET = UUID.randomUUID().toString();
  public static final int GATEWAY_PORT = freePort();

  private static final String SCRIPTS_SECRET = UUID.randomUUID().toString();
  private static final int PORT = freePort();
  private static final GenericContainer<?> CONTAINER = container();
  private static final Path SECRETS = startWithPeople();

  private LocalKeycloak() {}

  public static Path secrets() {
    return SECRETS;
  }

  public static String gatewayAddress() {
    return "http://localhost:" + GATEWAY_PORT;
  }

  public static String issuer() {
    return "http://localhost:" + PORT + "/realms/faultline";
  }

  public static void makePeople() {
    makePeople(SECRETS);
  }

  public static void pause() {
    CONTAINER.getDockerClient().pauseContainerCmd(CONTAINER.getContainerId()).exec();
  }

  public static void resume() {
    if (CONTAINER.getCurrentContainerInfo().getState().getPaused()) {
      CONTAINER.getDockerClient().unpauseContainerCmd(CONTAINER.getContainerId()).exec();
    }
  }

  private static Path startWithPeople() {
    CONTAINER.start();
    try {
      Path folder = Files.createTempDirectory("faultline-people");
      Files.writeString(folder.resolve("keycloak_scripts_client"), SCRIPTS_SECRET);
      makePeople(folder);
      return folder;
    } catch (IOException refused) {
      throw new UncheckedIOException(refused);
    }
  }

  private static void makePeople(Path folder) {
    try {
      ProcessBuilder script =
          new ProcessBuilder(
              "python3", PinnedImages.REPOSITORY.resolve("scripts/people.py").toString(), "create");
      script.environment().put("FAULTLINE_SECRETS_DIR", folder.toString());
      script.environment().put("FAULTLINE_KEYCLOAK", "http://localhost:" + PORT);
      Process run = script.redirectErrorStream(true).start();
      String output = new String(run.getInputStream().readAllBytes());
      if (run.waitFor() != 0) {
        throw new IllegalStateException(output);
      }
    } catch (IOException refused) {
      throw new UncheckedIOException(refused);
    } catch (InterruptedException stopped) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(stopped);
    }
  }

  private static GenericContainer<?> container() {
    GenericContainer<?> keycloak =
        new GenericContainer<>(PinnedImages.named("KEYCLOAK", "keycloak/keycloak"))
            .withCopyFileToContainer(
                MountableFile.forHostPath(
                    PinnedImages.REPOSITORY.resolve("deploy/compose/keycloak/realm.json")),
                "/opt/keycloak/data/import/faultline-realm.json")
            .withEnv("KC_HOSTNAME", "http://localhost:" + PORT)
            .withEnv("KC_HOSTNAME_BACKCHANNEL_DYNAMIC", "true")
            .withEnv("GATEWAY_CLIENT_SECRET", GATEWAY_SECRET)
            .withEnv("SCRIPTS_CLIENT_SECRET", SCRIPTS_SECRET)
            .withEnv("GATEWAY_ADDRESS", gatewayAddress())
            .withEnv("GATEWAY_INSIDE_ADDRESS", "http://host.docker.internal:" + GATEWAY_PORT)
            .withExtraHost("host.docker.internal", "host-gateway")
            .withCommand("start-dev", "--import-realm")
            .waitingFor(
                Wait.forHttp("/realms/faultline")
                    .forPort(8080)
                    .withStartupTimeout(Duration.ofMinutes(3)));
    keycloak.setPortBindings(List.of("127.0.0.1:" + PORT + ":8080"));
    keycloak.addExposedPort(8080);
    return keycloak;
  }

  private static int freePort() {
    for (int tries = 0; tries < 50; tries++) {
      int port = ThreadLocalRandom.current().nextInt(22_000, 32_000);
      try (var free = ServerSocketChannel.open()) {
        free.bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), port));
        return port;
      } catch (IOException taken) {
        continue;
      }
    }
    throw new IllegalStateException("no free port between 22000 and 32000");
  }
}
