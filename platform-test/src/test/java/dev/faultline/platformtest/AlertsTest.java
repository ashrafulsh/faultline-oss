package dev.faultline.platformtest;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.yaml.snakeyaml.Yaml;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class AlertsTest {

  private static final Path REPOSITORY = Path.of("..");
  private static final Path OBSERVABILITY = REPOSITORY.resolve("deploy/observability");
  private static final Path RUNBOOKS = REPOSITORY.resolve("docs/runbooks");
  private static final List<String> PARTS =
      List.of(
          "## What people see",
          "## How to confirm it",
          "## First action",
          "## How to know it is over",
          "## Whom to tell");

  @TestFactory
  Stream<DynamicTest> f04_everyAlertHasItsRunbookWithEachPart() throws IOException {
    return alerts().stream()
        .map(
            alert ->
                DynamicTest.dynamicTest(
                    String.valueOf(alert.get("uid")),
                    () -> {
                      String runbook = "docs/runbooks/" + alert.get("uid") + ".md";
                      assertThat((Map<?, ?>) alert.get("annotations"))
                          .extracting("runbook")
                          .isEqualTo(runbook);
                      assertThat(Files.readAllLines(REPOSITORY.resolve(runbook)))
                          .containsSubsequence(PARTS);
                    }));
  }

  @Test
  void f04_noRunbookIsWithoutItsAlert() throws IOException {
    List<String> known = alerts().stream().map(alert -> alert.get("uid") + ".md").toList();
    assertThat(known).hasSizeGreaterThanOrEqualTo(4).doesNotHaveDuplicates();
    try (Stream<Path> runbooks = Files.list(RUNBOOKS)) {
      assertThat(runbooks.map(file -> file.getFileName().toString()))
          .containsExactlyInAnyOrderElementsOf(known);
    }
  }

  @TestFactory
  Stream<DynamicTest> everyPanelAsksSomething() throws IOException {
    List<Path> boards;
    try (Stream<Path> found = Files.list(OBSERVABILITY.resolve("dashboards"))) {
      boards = found.sorted().toList();
    }
    assertThat(boards).hasSize(3);
    return boards.stream()
        .map(
            board ->
                DynamicTest.dynamicTest(
                    board.getFileName().toString(),
                    () -> {
                      JsonNode panels =
                          JsonMapper.shared().readTree(Files.readString(board)).path("panels");
                      assertThat(panels.values())
                          .isNotEmpty()
                          .allSatisfy(
                              panel ->
                                  assertThat(panel.at("/targets/0/expr").asString()).isNotBlank());
                    }));
  }

  private static List<Map<String, Object>> alerts() throws IOException {
    Map<String, List<Map<String, List<Map<String, Object>>>>> file =
        new Yaml().load(Files.readString(OBSERVABILITY.resolve("alerts.yaml")));
    return file.get("groups").getFirst().get("rules");
  }
}
