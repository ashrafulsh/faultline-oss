package dev.faultline.platformtest;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.yaml.snakeyaml.Yaml;

class ComposeTest {

  private static final Path REPOSITORY = Path.of("..");
  private static final Pattern LOCAL_PORT = Pattern.compile("127\\.0\\.0\\.1:(\\d+):\\d+(?:/udp)?");
  private static final Pattern MEBIBYTES = Pattern.compile("(\\d+)m");

  @TestFactory
  Stream<DynamicTest> everyContainerIsConfined() throws IOException {
    return services().entrySet().stream()
        .map(
            service ->
                DynamicTest.dynamicTest(
                    service.getKey(), () -> assertConfined(service.getValue())));
  }

  @ParameterizedTest
  @CsvSource({"core, 4800", "full, 5824"})
  void limitsAddUpToWhatTheStartScriptAsksFor(String profile, int mebibytes) throws IOException {
    int total =
        services().values().stream()
            .filter(service -> list(service, "profiles").contains(profile))
            .mapToInt(service -> firstNumber(MEBIBYTES, String.valueOf(service.get("mem_limit"))))
            .sum();

    assertThat(total).isEqualTo(mebibytes);
    assertThat(Files.readString(REPOSITORY.resolve("scripts/up.sh")))
        .contains("[" + profile + "]=" + mebibytes);
  }

  @Test
  void f02_keycloakBuildVolumeBelongsToOneImage() throws IOException {
    String image =
        Files.readAllLines(REPOSITORY.resolve("deploy/compose/images.txt")).stream()
            .filter(line -> line.startsWith("KEYCLOAK_IMAGE="))
            .map(line -> line.replaceAll(".*@sha256:(.{12}).*", "$1"))
            .findFirst()
            .orElseThrow();

    assertThat(Files.readString(REPOSITORY.resolve("deploy/compose/compose.yaml")))
        .contains("name: faultline-oss_keycloak-build-" + image + "\n");
  }

  @Test
  void f03T10_networksOfTheDevicesLeadNowhereElseAndHoldNoStore() throws IOException {
    for (String devices : List.of("devices", "devices-ostrel")) {
      assertThat(networks().get(devices)).containsEntry("internal", true);
      assertThat(services())
          .allSatisfy(
              (name, service) ->
                  assertThat(list(service, "networks").contains(devices))
                      .isEqualTo(List.of("intake", "simnet").contains(name)));
    }
  }

  @Test
  void f07_simulatorReachesNoStoreAndNoServiceButIntake() throws IOException {
    assertThat(list(services().get("simnet"), "networks"))
        .containsExactlyInAnyOrder("devices", "devices-ostrel", "simnet-control");
    assertThat(services())
        .allSatisfy(
            (name, service) ->
                assertThat(list(service, "networks").contains("simnet-control"))
                    .isEqualTo("simnet".equals(name)));
  }

  @Test
  void f04_collectorReachesNoStoreAndNoStoreReachesTheCollector() throws IOException {
    assertThat(list(services().get("otel-lgtm"), "networks")).containsExactly("telemetry");
    assertThat(services())
        .allSatisfy(
            (name, service) ->
                assertThat(list(service, "networks").contains("telemetry"))
                    .isEqualTo(
                        List.of("gateway", "intake", "inventory", "fault", "otel-lgtm")
                            .contains(name)));
  }

  @Test
  void f08_onlyIntakeGetsItsKeyAndNoServiceTheLoginOfAnother() throws IOException {
    assertThat(services())
        .allSatisfy(
            (name, service) -> {
              assertThat(String.valueOf(service.get("secrets")).contains("intake_kek"))
                  .isEqualTo("intake".equals(name));
              assertThat(list(service, "secrets").stream().filter(ComposeTest::isDatabaseLogin))
                  .allSatisfy(
                      login ->
                          assertThat(name)
                              .isIn("postgres", login.replaceAll("postgres_|_[a-z]+$", "")));
            });
  }

  private static boolean isDatabaseLogin(String secret) {
    return secret.matches("postgres_[a-z]+_[a-z]+");
  }

  private static void assertConfined(Map<String, Object> service) {
    assertThat(list(service, "ports"))
        .allSatisfy(port -> assertThat(firstNumber(LOCAL_PORT, port)).isBetween(21100, 21199));
    assertThat(String.valueOf(service.get("mem_limit"))).matches(MEBIBYTES);
    assertThat(service).containsEntry("read_only", true);
    assertThat(list(service, "cap_drop")).containsExactly("ALL");
    assertThat(list(service, "security_opt")).contains("no-new-privileges:true");
    assertThat(String.valueOf(service.get("user"))).matches("[1-9][0-9]*:[0-9]+");
    assertThat(service).containsKey("healthcheck").doesNotContainKey("privileged");
    assertThat(image(service)).matches("\\$\\{[A-Z_]+_IMAGE}|faultline/[a-z]+:local");
  }

  private static int firstNumber(Pattern pattern, String text) {
    Matcher matcher = pattern.matcher(text);
    assertThat(matcher.matches()).as("%s in the form %s", text, pattern).isTrue();
    return Integer.parseInt(matcher.group(1));
  }

  private static String image(Map<String, Object> service) {
    return String.valueOf(service.get("image"));
  }

  private static List<String> list(Map<String, Object> service, String key) {
    return switch (service.get(key)) {
      case List<?> values -> values.stream().map(String::valueOf).toList();
      case Map<?, ?> values -> values.keySet().stream().map(String::valueOf).toList();
      case null, default -> List.of();
    };
  }

  private static Map<String, Map<String, Object>> services() throws IOException {
    return part("services");
  }

  private static Map<String, Map<String, Object>> networks() throws IOException {
    return part("networks");
  }

  private static Map<String, Map<String, Object>> part(String name) throws IOException {
    Map<String, Map<String, Map<String, Object>>> compose =
        new Yaml().load(Files.readString(REPOSITORY.resolve("deploy/compose/compose.yaml")));
    return compose.get(name);
  }
}
