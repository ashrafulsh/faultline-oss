package dev.faultline.intake;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import javax.sql.DataSource;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.EnumerablePropertySource;
import org.springframework.jdbc.core.simple.JdbcClient;

final class IntakeProcess {

  private static final int FIRST_PORT = 22_000;
  private static final int LAST_PORT = 32_000;

  final String instance = "t-" + UUID.randomUUID();
  final int syslogPort = port();
  final int trapPort = port();
  private final Path folder = Files.createTempDirectory("intake");
  private final JdbcClient runs;
  private Process process;

  IntakeProcess(ConfigurableEnvironment environment, DataSource platformLogin) throws IOException {
    this(environment, platformLogin, Map.of());
  }

  IntakeProcess(
      ConfigurableEnvironment environment, DataSource platformLogin, Map<String, String> more)
      throws IOException {
    runs = JdbcClient.create(platformLogin);
    Properties settings = new Properties();
    EnumerablePropertySource<?> ofTheTest =
        (EnumerablePropertySource<?>) environment.getPropertySources().get("test");
    for (String name : ofTheTest.getPropertyNames()) {
      settings.setProperty(name, String.valueOf(ofTheTest.getProperty(name)));
    }
    settings.setProperty("server.port", "0");
    settings.setProperty("faultline.snmp.instance", instance);
    settings.setProperty("faultline.snmp.trap-port", Integer.toString(trapPort));
    settings.setProperty("faultline.syslog.udp-port", Integer.toString(syslogPort));
    settings.setProperty("faultline.spool.folder", folder.resolve("spool").toString());
    settings.putAll(more);
    try (OutputStream file = Files.newOutputStream(folder.resolve("test.properties"))) {
      settings.store(file, null);
    }
  }

  void start() throws IOException {
    int before = begun();
    launch();
    await()
        .atMost(Duration.ofSeconds(60))
        .pollInterval(Duration.ofMillis(100))
        .until(
            () -> {
              assertThat(process.isAlive()).as("see " + log()).isTrue();
              return begun() > before;
            });
  }

  String startThatFails() throws IOException, InterruptedException {
    launch();
    assertThat(process.waitFor(60, TimeUnit.SECONDS)).as("see " + log()).isTrue();
    assertThat(process.exitValue()).isNotZero();
    return said();
  }

  private void launch() throws IOException {
    process =
        new ProcessBuilder(
                List.of(
                    Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                    "-Xmx320m",
                    "-XX:+UseSerialGC",
                    "-XX:TieredStopAtLevel=1",
                    "-cp",
                    withoutTheTests(),
                    IntakeApplication.class.getName(),
                    "--spring.config.additional-location=" + folder.resolve("test.properties")))
            .redirectErrorStream(true)
            .redirectOutput(ProcessBuilder.Redirect.appendTo(log().toFile()))
            .start();
  }

  boolean isAlive() {
    return process.isAlive();
  }

  String said() throws IOException {
    return Files.readString(log());
  }

  void kill() throws InterruptedException {
    process.destroyForcibly().waitFor();
  }

  void hold() throws IOException, InterruptedException {
    signal("-STOP");
  }

  void goOn() throws IOException, InterruptedException {
    signal("-CONT");
  }

  private void signal(String which) throws IOException, InterruptedException {
    new ProcessBuilder("kill", which, Long.toString(process.pid())).start().waitFor();
  }

  void endGracefully(Duration longest) throws InterruptedException {
    process.destroy();
    assertThat(process.waitFor(longest.toSeconds(), TimeUnit.SECONDS)).as("see " + log()).isTrue();
  }

  void awaitWrite() {
    String before = lastWrite();
    await()
        .atMost(Duration.ofSeconds(20))
        .pollInterval(Duration.ofMillis(10))
        .until(() -> !lastWrite().equals(before));
  }

  long droppedByTheKernel() throws IOException {
    String socket = ":%04X".formatted(syslogPort);
    long dropped = 0;
    int sockets = 0;
    for (String table : List.of("udp", "udp6")) {
      for (String line : Files.readAllLines(Path.of("/proc/net", table))) {
        String[] columns = line.trim().split("\\s+");
        if (columns[1].endsWith(socket)) {
          dropped += Long.parseLong(columns[columns.length - 1]);
          sockets++;
        }
      }
    }
    assertThat(sockets).as("sockets of the listener").isEqualTo(1);
    return dropped;
  }

  boolean endedClean() {
    return runs.sql(
            "select clean from intake_run where instance = ? order by started_at desc limit 1")
        .param(instance)
        .query(Boolean.class)
        .single();
  }

  void close() throws InterruptedException {
    if (process != null) {
      kill();
    }
  }

  private Path log() {
    return folder.resolve("intake.log");
  }

  private int begun() {
    return runs.sql("select count(*) from intake_run where instance = ?")
        .param(instance)
        .query(Integer.class)
        .single();
  }

  private String lastWrite() {
    return runs.sql("select max(last_flush_at)::text from intake_run where instance = ?")
        .param(instance)
        .query(String.class)
        .single();
  }

  private static String withoutTheTests() {
    return Stream.of(System.getProperty("java.class.path").split(File.pathSeparator))
        .filter(one -> !one.replaceAll("/$", "").endsWith("test-classes"))
        .collect(Collectors.joining(File.pathSeparator));
  }

  private static int port() {
    return ThreadLocalRandom.current().nextInt(FIRST_PORT, LAST_PORT);
  }
}
