package dev.faultline.simnet;

import static org.assertj.core.api.Assertions.assertThat;

import dev.faultline.platformtest.PinnedImages;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.snmp4j.PDU;
import org.testcontainers.containers.Container.ExecResult;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.images.builder.ImageFromDockerfile;
import org.testcontainers.utility.MountableFile;

class SimnetIT {

  private static final String AUTHENTICATION = UUID.randomUUID().toString();
  private static final String PRIVACY = UUID.randomUUID().toString();
  private static final String AS_POLLER =
      " -v3 -l authPriv -u fl-poller -a SHA-256 -A %s -x AES -X %s -t 60 -r 0 "
          .formatted(AUTHENTICATION, PRIVACY);

  @TempDir private static Path network;
  @TempDir private static Path secrets;

  private static GenericContainer<?> simnet;

  @BeforeAll
  static void start() throws Exception {
    Networks.made(network, Networks.SEED);
    Files.writeString(secrets.resolve("snmp_poller_auth"), AUTHENTICATION);
    Files.writeString(secrets.resolve("snmp_poller_privacy"), PRIVACY);
    Path library = Path.of(PDU.class.getProtectionDomain().getCodeSource().getLocation().toURI());
    String jre =
        PinnedImages.named("JRE", "eclipse-temurin")
            .asCanonicalNameString()
            .replaceFirst(":[^@]+@", "@");
    simnet =
        new GenericContainer<>(
                new ImageFromDockerfile()
                    .withDockerfileFromBuilder(
                        image -> image.from(jre).run("apk add --no-cache net-snmp-tools").build()))
            .withCopyFileToContainer(MountableFile.forHostPath("target/classes"), "/app/classes")
            .withCopyFileToContainer(MountableFile.forHostPath(library), "/app/snmp4j.jar")
            .withCopyFileToContainer(MountableFile.forHostPath(network), "/network")
            .withCopyFileToContainer(MountableFile.forHostPath(secrets), "/secrets")
            .withCreateContainerCmdModifier(
                command -> command.getHostConfig().withMemory(320L * 1024 * 1024))
            .withCommand(
                "java",
                "-XX:MaxRAMPercentage=45",
                "-XX:+UseSerialGC",
                "-cp",
                "/app/classes:/app/snmp4j.jar",
                "dev.faultline.simnet.Simnet",
                "/network",
                "/secrets",
                "veldmark=127.0.0.1",
                "ostrel=127.0.0.1")
            .waitingFor(
                Wait.forLogMessage("220 agents answer\n", 1)
                    .withStartupTimeout(Duration.ofMinutes(2)));
    simnet.start();
  }

  @AfterAll
  static void stop() {
    simnet.stop();
  }

  @Test
  void anotherSnmpProgramWalksTheInterfacesOfTheFirstAgent() throws Exception {
    String names = output("snmpwalk -On" + AS_POLLER + "127.0.0.1:10001 1.3.6.1.2.1.31.1.1.1");

    assertThat(names)
        .contains(".1.3.6.1.2.1.31.1.1.1.1.1 = STRING: if1\n")
        .contains(".1.3.6.1.2.1.31.1.1.1.1.24 = STRING: if24\n")
        .contains(".1.3.6.1.2.1.31.1.1.1.6.1 = Counter64: ")
        .contains(".1.3.6.1.2.1.31.1.1.1.15.1 = Gauge32: 100000");
    assertThat(names.lines()).hasSize(24 * 9);
  }

  @Test
  void anotherSnmpProgramLearnsTheEngineAndReadsEveryTable() throws Exception {
    String all = output("snmpwalk -On" + AS_POLLER + "127.0.0.1:10003 1");

    assertThat(all)
        .contains(".1.3.6.1.2.1.1.5.0 = STRING: NR-AGG-01\n")
        .contains(".1.0.8802.1.1.2.1.4.1.1.9.0.1.1 = STRING: \"NR-CORE-01\"")
        .doesNotContain("Error");
  }

  @Test
  void allAgentsAnswerFiftyRowsWithinAMinuteInTheMemoryTheyHave() throws Exception {
    long begin = System.nanoTime();
    String rows =
        output(
            "mkdir /tmp/rows && seq 10001 10220 | xargs -P 8 -I PORT sh -c 'snmpbulkget -On -Cn0 -Cr50"
                + AS_POLLER
                + "127.0.0.1:PORT 1.3.6.1.2.1 > /tmp/rows/PORT' && cat /tmp/rows/*");
    Duration spent = Duration.ofNanos(System.nanoTime() - begin);
    String memory = output("grep -E 'VmHWM|VmRSS' /proc/1/status");

    assertThat(rows.lines().filter(row -> row.startsWith(".1."))).hasSize(220 * 50);
    assertThat(spent).isLessThan(Duration.ofSeconds(60));
    System.out.println("220 agents: " + spent.toMillis() + " ms, " + memory.replace('\n', ' '));
  }

  private static String output(String command) throws IOException, InterruptedException {
    ExecResult result = simnet.execInContainer("sh", "-c", command);
    assertThat(result.getExitCode()).as(result.getStderr()).isZero();
    return result.getStdout();
  }
}
