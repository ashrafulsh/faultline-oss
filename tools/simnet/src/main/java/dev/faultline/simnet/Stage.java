package dev.faultline.simnet;

import dev.faultline.simnet.Scenario.Truth;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

final class Stage implements AutoCloseable {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final int MOST_AT_ONCE = 20;
  private static final double FASTEST = 1_000;

  private final List<Operator> operators;
  private final NetworkModel network;
  private final Path scenarios;
  private final Path truths;
  private final Clock clock;
  private final Tally tally = new Tally();
  private final Map<String, Run> runs = new ConcurrentHashMap<>();

  Stage(List<Operator> operators, Path scenarios, Path truths, Clock clock) throws IOException {
    this.operators = List.copyOf(operators);
    this.scenarios = scenarios;
    this.truths = Files.createDirectories(truths);
    this.clock = clock;
    network = NetworkModel.join(operators.stream().map(Operator::network).toList());
  }

  String start(String name, double speed) throws IOException {
    Path file = scenarios.resolve(name + ".yaml");
    if (!name.matches("[a-z0-9-]{1,40}") || name.equals("drift") || !Files.isRegularFile(file)) {
      throw new NoSuchElementException("no scenario is named so");
    }
    return start(name, Scenario.read(file), speed);
  }

  String byHand(String step) throws IOException {
    return start("by-hand", Scenario.byHand(step), 1);
  }

  private synchronized String start(String name, Scenario scenario, double speed)
      throws IOException {
    if (!(speed > 0 && speed <= FASTEST)) {
      throw new IllegalArgumentException("speed goes from above 0 to 1000");
    }
    if (runs.values().stream().filter(run -> run.view().state() == Run.State.RUNNING).count()
        >= MOST_AT_ONCE) {
      throw new IllegalStateException(MOST_AT_ONCE + " scenarios run already");
    }
    String id = UUID.randomUUID().toString();
    Plan plan = Plan.of(scenario, network, name);
    StringBuilder lines = new StringBuilder();
    for (Truth truth : scenario.truth()) {
      Map<String, Object> line = new LinkedHashMap<>();
      line.put("scenarioRun", id);
      line.put("rootResource", truth.root());
      line.put("rootAlarm", truth.alarm());
      line.put("members", truth.members());
      line.put("notMembers", truth.notMembers());
      lines.append(JSON.writeValueAsString(line)).append('\n');
    }
    Files.writeString(truths.resolve(id + ".jsonl"), lines);
    Run run = new Run(id, name, plan, this::operator, speed, tally, clock);
    runs.put(id, run);
    Thread.ofPlatform().name("run-" + name).daemon().start(run);
    return id;
  }

  Run run(String id) {
    return Optional.ofNullable(runs.get(id))
        .orElseThrow(() -> new NoSuchElementException("no run has this id"));
  }

  String truth(String id) throws IOException {
    return Files.readString(truths.resolve(run(id).view().runId() + ".jsonl"));
  }

  void mute(String element, boolean muted) {
    operator(element).device(element).mute(muted);
  }

  void giveVesLogin(String element, JsonNode login) {
    operator(element)
        .giveVesLogin(
            element, login.required("user").asString(), login.required("password").asString());
  }

  List<Tally.Line> counters() {
    return tally.lines();
  }

  synchronized void reset() throws InterruptedException {
    for (Run run : runs.values()) {
      run.stopAndWait();
    }
    runs.clear();
    operators.forEach(Operator::renew);
    tally.clear();
  }

  private Operator operator(String element) {
    return operators.stream()
        .filter(operator -> operator.has(element))
        .findFirst()
        .orElseThrow(() -> new NoSuchElementException("no element is named so"));
  }

  @Override
  public void close() throws IOException {
    runs.values().forEach(Run::stop);
    for (Operator operator : operators) {
      operator.close();
    }
  }
}
