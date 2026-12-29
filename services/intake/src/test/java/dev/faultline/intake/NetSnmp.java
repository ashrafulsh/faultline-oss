package dev.faultline.intake;

import static org.assertj.core.api.Assertions.assertThat;

import dev.faultline.platformtest.PinnedImages;
import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.net.SocketTimeoutException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.testcontainers.containers.Container.ExecResult;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.images.builder.ImageFromDockerfile;

final class NetSnmp {

  static final String LINK_DOWN = "1.3.6.1.6.3.1.1.5.3";
  static final String IF_INDEX = "1.3.6.1.2.1.2.2.1.1.7";

  private static final GenericContainer<?> CONTAINER = container();

  private NetSnmp() {}

  private static GenericContainer<?> container() {
    String base =
        PinnedImages.named("JRE", "eclipse-temurin")
            .asCanonicalNameString()
            .replaceFirst(":[^:@]+@", "@");
    GenericContainer<?> tools =
        new GenericContainer<>(
                new ImageFromDockerfile("faultline-test-net-snmp", false)
                    .withDockerfileFromBuilder(
                        file ->
                            file.from(base)
                                .run("apk add --no-cache net-snmp-tools")
                                .entryPoint("sleep", "infinity")))
            .withExtraHost("host.docker.internal", "host-gateway");
    tools.start();
    return tools;
  }

  record Signer(
      String engine,
      String user,
      String auth,
      String authPhrase,
      String privacy,
      String privacyPhrase) {

    static Signer standard(String engine) {
      return new Signer(engine, "nms", "SHA-256", RegistryTest.AUTH, "AES", RegistryTest.PRIVACY);
    }

    Signer with(String otherAuthPhrase) {
      return new Signer(engine, user, auth, otherAuthPhrase, privacy, privacyPhrase);
    }

    byte[] linkDown(int boots, int seconds) throws Exception {
      return trap("authPriv", boots, seconds, IF_INDEX, "i", "7");
    }

    byte[] trap(String level, int boots, int seconds, String... values) throws Exception {
      List<String> command =
          new ArrayList<>(List.of("snmptrap", "-v3", "-e", "0x" + engine, "-u", user, "-l", level));
      if (!level.equals("noAuthNoPriv")) {
        command.addAll(List.of("-a", auth, "-A", authPhrase));
      }
      if (level.equals("authPriv")) {
        command.addAll(List.of("-x", privacy, "-X", privacyPhrase));
      }
      command.addAll(List.of("-Z", boots + "," + seconds));
      return caught(command, values);
    }
  }

  record Informer(String user, String authPhrase, String privacyPhrase) {

    Informer {
      assertThat(CONTAINER.isRunning()).as("the device runs before its first message").isTrue();
    }

    Informer(String user) {
      this(user, RegistryTest.AUTH, RegistryTest.PRIVACY);
    }

    boolean isAnswered(int port, int retries, int seconds) throws Exception {
      return isAnswered(port, retries, seconds, 7);
    }

    boolean isAnswered(int port, int retries, int seconds, int value) throws Exception {
      List<String> command = command(retries, seconds);
      command.addAll(List.of("host.docker.internal:" + port, "123456", LINK_DOWN));
      command.addAll(List.of(IF_INDEX, "i", Integer.toString(value)));
      return CompletableFuture.supplyAsync(
              () -> exitCode(command) == 0, task -> Thread.ofVirtual().start(task))
          .completeOnTimeout(false, (retries + 1L) * seconds + 20, TimeUnit.SECONDS)
          .get();
    }

    private static int exitCode(List<String> command) {
      try {
        return CONTAINER.execInContainer(command.toArray(String[]::new)).getExitCode();
      } catch (IOException | InterruptedException broken) {
        throw new IllegalStateException(broken);
      }
    }

    byte[] addressedTo(String engine) throws Exception {
      List<String> command = command(0, 1);
      command.addAll(List.of("-e", "0x" + engine));
      return caught(false, command, IF_INDEX, "i", "7");
    }

    byte[] caughtOnItsWay(int port) throws Exception {
      try (DatagramSocket relay = new DatagramSocket(0, InetAddress.getByName("0.0.0.0"))) {
        AtomicReference<byte[]> last = new AtomicReference<>();
        Thread.ofVirtual().start(() -> relay(relay, port, last));
        assertThat(isAnswered(relay.getLocalPort(), 5, 2)).isTrue();
        return last.get();
      }
    }

    private static void relay(DatagramSocket relay, int port, AtomicReference<byte[]> last) {
      SocketAddress listener = new InetSocketAddress(InetAddress.getLoopbackAddress(), port);
      SocketAddress device = null;
      try {
        while (true) {
          DatagramPacket packet = new DatagramPacket(new byte[65_507], 65_507);
          relay.receive(packet);
          byte[] message = Arrays.copyOf(packet.getData(), packet.getLength());
          boolean isAnswer = packet.getSocketAddress().equals(listener);
          if (!isAnswer) {
            device = packet.getSocketAddress();
            last.set(message);
          }
          relay.send(new DatagramPacket(message, message.length, isAnswer ? device : listener));
        }
      } catch (IOException closed) {
        return;
      }
    }

    private List<String> command(int retries, int seconds) {
      return new ArrayList<>(
          List.of(
              "snmpinform",
              "-v3",
              "-u",
              user,
              "-l",
              "authPriv",
              "-a",
              "SHA-256",
              "-A",
              authPhrase,
              "-x",
              "AES",
              "-X",
              privacyPhrase,
              "-r",
              Integer.toString(retries),
              "-t",
              Integer.toString(seconds)));
    }
  }

  static byte[] version2c(String community) throws Exception {
    return caught(List.of("snmptrap", "-v2c", "-c", community), IF_INDEX, "i", "7");
  }

  static byte[] informOfVersion2c(String community) throws Exception {
    return caught(
        false,
        List.of("snmpinform", "-v2c", "-c", community, "-r", "0", "-t", "1"),
        IF_INDEX,
        "i",
        "7");
  }

  static Optional<byte[]> answer(String from, int port, byte[] message) throws IOException {
    try (DatagramSocket sender = new DatagramSocket(0, InetAddress.getByName(from))) {
      sender.setSoTimeout(5_000);
      sender.send(
          new DatagramPacket(message, message.length, InetAddress.getLoopbackAddress(), port));
      DatagramPacket packet = new DatagramPacket(new byte[65_507], 65_507);
      sender.receive(packet);
      return Optional.of(Arrays.copyOf(packet.getData(), packet.getLength()));
    } catch (SocketTimeoutException silence) {
      return Optional.empty();
    }
  }

  private static byte[] caught(List<String> start, String... values) throws Exception {
    return caught(true, start, values);
  }

  private static byte[] caught(boolean endsWell, List<String> start, String... values)
      throws Exception {
    try (DatagramSocket catcher = new DatagramSocket(0, InetAddress.getByName("0.0.0.0"))) {
      catcher.setSoTimeout(10_000);
      List<String> command = new ArrayList<>(start);
      command.addAll(
          List.of("host.docker.internal:" + catcher.getLocalPort(), "123456", LINK_DOWN));
      command.addAll(Arrays.asList(values));
      ExecResult done = CONTAINER.execInContainer(command.toArray(String[]::new));
      if (endsWell) {
        assertThat(done.getExitCode()).as(done.getStderr()).isZero();
      }
      DatagramPacket packet = new DatagramPacket(new byte[65_507], 65_507);
      catcher.receive(packet);
      return Arrays.copyOf(packet.getData(), packet.getLength());
    }
  }

  static void send(String from, int port, byte[]... messages) throws IOException {
    try (DatagramSocket sender = new DatagramSocket(0, InetAddress.getByName(from))) {
      for (byte[] message : messages) {
        sender.send(
            new DatagramPacket(message, message.length, InetAddress.getLoopbackAddress(), port));
      }
    }
  }
}
