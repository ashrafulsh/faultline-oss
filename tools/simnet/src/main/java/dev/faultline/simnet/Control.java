package dev.faultline.simnet;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.concurrent.Executors;
import tools.jackson.databind.json.JsonMapper;

final class Control implements AutoCloseable {

  static final String TOKEN = "X-Simnet-Token";

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final int LARGEST_BODY = 16_384;

  private record Answer(int status, String type, byte[] body) {}

  private final HttpServer server;
  private final Stage stage;
  private final byte[] token;
  private final Path model;

  Control(InetSocketAddress address, Stage stage, String token, Path model) throws IOException {
    this.stage = stage;
    this.token = token.getBytes(StandardCharsets.UTF_8);
    this.model = model;
    server = HttpServer.create(address, 0);
    server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
    server.createContext("/", this::handle);
    server.start();
  }

  int port() {
    return server.getAddress().getPort();
  }

  private void handle(HttpExchange exchange) throws IOException {
    try (exchange) {
      Answer answer = answer(exchange);
      exchange.getResponseHeaders().set("Content-Type", answer.type());
      exchange.sendResponseHeaders(
          answer.status(), answer.body().length == 0 ? -1 : answer.body().length);
      exchange.getResponseBody().write(answer.body());
    }
  }

  private Answer answer(HttpExchange exchange) throws IOException {
    String asked = exchange.getRequestMethod() + " " + exchange.getRequestURI().getPath();
    if (asked.equals("GET /health")) {
      return json(200, Map.of("status", "UP"));
    }
    String given = exchange.getRequestHeaders().getFirst(TOKEN);
    if (given == null || !MessageDigest.isEqual(token, given.getBytes(StandardCharsets.UTF_8))) {
      return problem(401, "the header " + TOKEN + " is missing or wrong");
    }
    try {
      return route(asked.split("/", -1), exchange);
    } catch (NoSuchElementException missing) {
      return problem(404, missing.getMessage());
    } catch (IllegalStateException busy) {
      return problem(429, busy.getMessage());
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      return problem(503, "the simulator ends");
    } catch (RuntimeException wrong) {
      return problem(400, String.valueOf(wrong.getMessage()).lines().findFirst().orElse(""));
    }
  }

  private Answer route(String[] asked, HttpExchange exchange)
      throws IOException, InterruptedException {
    String route =
        switch (asked.length) {
          case 2 -> asked[0] + "/" + asked[1];
          case 3 -> asked[0] + "/" + asked[1] + "/*";
          case 4 -> asked[0] + "/" + asked[1] + "/*/" + asked[3];
          default -> "";
        };
    return switch (route) {
      case "POST /scenarios/*/runs" ->
          json(202, Map.of("runId", stage.start(asked[2], speed(exchange))));
      case "POST /steps" ->
          json(
              202,
              Map.of("runId", stage.byHand(new String(body(exchange), StandardCharsets.UTF_8))));
      case "GET /runs/*" -> json(200, stage.run(asked[2]).view());
      case "DELETE /runs/*" -> {
        stage.run(asked[2]).stop();
        yield nothing();
      }
      case "GET /runs/*/truth" ->
          new Answer(
              200, "application/jsonl", stage.truth(asked[2]).getBytes(StandardCharsets.UTF_8));
      case "POST /elements/*/mute", "DELETE /elements/*/mute" -> {
        stage.mute(asked[2], asked[0].startsWith("POST"));
        yield nothing();
      }
      case "PUT /elements/*/ves-login" -> {
        stage.giveVesLogin(asked[2], JSON.readTree(body(exchange)));
        yield nothing();
      }
      case "POST /reset" -> {
        stage.reset();
        yield nothing();
      }
      case "GET /counters" -> json(200, stage.counters());
      case "GET /model.csv" -> new Answer(200, "text/csv", Files.readAllBytes(model));
      default -> throw new NoSuchElementException("nothing is here");
    };
  }

  private static byte[] body(HttpExchange exchange) throws IOException {
    return exchange.getRequestBody().readNBytes(LARGEST_BODY);
  }

  private static double speed(HttpExchange exchange) {
    String query = exchange.getRequestURI().getQuery();
    return query == null ? 1 : Double.parseDouble(query.replaceFirst("^speed=", ""));
  }

  private static Answer json(int status, Object body) {
    return new Answer(status, "application/json", JSON.writeValueAsBytes(body));
  }

  private static Answer problem(int status, String text) {
    return json(status, Map.of("error", String.valueOf(text)));
  }

  private static Answer nothing() {
    return new Answer(204, "application/json", new byte[0]);
  }

  @Override
  public void close() {
    server.stop(0);
  }
}
