package dev.faultline.intake;

import static org.assertj.core.api.Assertions.assertThat;

import dev.faultline.platformtest.PinnedImages;
import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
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

  static byte[] version2c(String community) throws Exception {
    return caught(List.of("snmptrap", "-v2c", "-c", community), IF_INDEX, "i", "7");
  }

  private static byte[] caught(List<String> start, String... values) throws Exception {
    try (DatagramSocket catcher = new DatagramSocket(0, InetAddress.getByName("0.0.0.0"))) {
      catcher.setSoTimeout(10_000);
      List<String> command = new ArrayList<>(start);
      command.addAll(
          List.of("host.docker.internal:" + catcher.getLocalPort(), "123456", LINK_DOWN));
      command.addAll(Arrays.asList(values));
      ExecResult done = CONTAINER.execInContainer(command.toArray(String[]::new));
      assertThat(done.getExitCode()).as(done.getStderr()).isZero();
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
