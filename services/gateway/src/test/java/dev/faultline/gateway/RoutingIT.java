package dev.faultline.gateway;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.time.Duration;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureRestTestClient;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.client.RestTestClient;
import org.springframework.web.servlet.function.RouterFunction;
import org.springframework.web.servlet.function.RouterFunctions;
import org.springframework.web.servlet.function.ServerResponse;

@SpringBootTest(
    webEnvironment = WebEnvironment.RANDOM_PORT,
    properties = "spring.http.clients.read-timeout=1s")
@AutoConfigureRestTestClient
class RoutingIT {

  private static final HttpServer FAULT = fault();

  private final RestTestClient client;

  @LocalServerPort private int port;

  @Autowired
  RoutingIT(RestTestClient client) {
    this.client =
        client.mutate().defaultHeader(HttpHeaders.AUTHORIZATION, "Bearer of.a.program").build();
  }

  @DynamicPropertySource
  static void pointAtTheStub(DynamicPropertyRegistry settings) {
    String address = "127.0.0.1:" + FAULT.getAddress().getPort();
    settings.add("FAULT_ADDRESS", () -> address);
    settings.add("INVENTORY_ADDRESS", () -> address);
    settings.add("INTAKE_ADDRESS", () -> address);
  }

  @AfterAll
  static void stopTheStub() {
    FAULT.stop(0);
  }

  @Test
  void faultPathReachesFaultUnchanged() {
    client
        .post()
        .uri("/api/fault/v1/slice-events?from=console")
        .contentType(MediaType.APPLICATION_JSON)
        .body("{\"body\":\"hello\"}")
        .exchange()
        .expectStatus()
        .isCreated()
        .expectBody(String.class)
        .isEqualTo("POST /api/fault/v1/slice-events?from=console {\"body\":\"hello\"}");
  }

  @ParameterizedTest
  @ValueSource(strings = {"/api/inventory/v1/tenant", "/api/intake/v1/sources"})
  void pathOfEveryOtherServiceReachesItToo(String path) {
    client
        .get()
        .uri(path)
        .exchange()
        .expectStatus()
        .isCreated()
        .expectBody(String.class)
        .isEqualTo("GET " + path + " ");
  }

  @Test
  void serviceLearnsTheAddressThatTheGatewaySawAndNotTheOneTheCallerNamed() {
    client
        .get()
        .uri("/api/fault/who-asks")
        .header("X-Faultline-Client", "192.0.2.66")
        .exchange()
        .expectBody(String.class)
        .isEqualTo("[127.0.0.1]");
  }

  @Test
  void callerCannotMakeTheGatewayForgetTheAddress() throws IOException {
    assertThat(
            spoken(
                """
                GET /api/fault/who-asks HTTP/1.1
                Host: 127.0.0.1
                Authorization: Bearer of.a.program
                Connection: X-Faultline-Client, close

                """))
        .contains(" 201 ")
        .endsWith("[127.0.0.1]");
  }

  @Test
  void callerThatNeverFinishesItsRequestIsHungUpOn() {
    assertTimeoutPreemptively(
        Duration.ofSeconds(12), () -> assertThat(spoken("GET / HTTP/1.1\nHost: x\n")).isEmpty());
  }

  private String spoken(String request) throws IOException {
    try (Socket line = new Socket(InetAddress.getLoopbackAddress(), port)) {
      line.setSoTimeout(15_000);
      line.getOutputStream().write(request.replace("\n", "\r\n").getBytes(UTF_8));
      return new String(line.getInputStream().readAllBytes(), UTF_8).strip();
    }
  }

  @Test
  void f04T05_serviceBehindGoesOnWithTheTraceOfTheBrowser() {
    client
        .get()
        .uri("/api/fault/which-trace")
        .header("traceparent", "00-0af7651916cd43dd8448eb211c80319c-00f067aa0ba902b7-01")
        .exchange()
        .expectBody(String.class)
        .value(
            header ->
                assertThat(header)
                    .startsWith("00-0af7651916cd43dd8448eb211c80319c-")
                    .doesNotContain("00f067aa0ba902b7"));
  }

  @Test
  void inventoryPathReachesInventoryUnchanged() {
    client
        .patch()
        .uri("/api/inventory/v1/tenants/7")
        .contentType(MediaType.APPLICATION_JSON)
        .body("{\"status\":\"ACTIVE\"}")
        .exchange()
        .expectStatus()
        .isCreated()
        .expectBody(String.class)
        .isEqualTo("PATCH /api/inventory/v1/tenants/7 {\"status\":\"ACTIVE\"}");
  }

  @ParameterizedTest
  @ValueSource(strings = {"/api/fault/hangs-up", "/api/fault/never-answers"})
  void silentServiceGivesAProblem(String path) {
    client
        .get()
        .uri(path)
        .exchange()
        .expectStatus()
        .isEqualTo(503)
        .expectHeader()
        .contentType(MediaType.APPLICATION_PROBLEM_JSON)
        .expectBody()
        .jsonPath("$.type")
        .isEqualTo("https://faultline.dev/problems/service-unavailable");
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "/",
        "/index.html",
        "/events",
        "/events/",
        "/admin/access",
        "/admin/tenants",
        "/admin/settings",
        "/admin/audit",
        "/sign-in/failed",
        "/sign-in/ended"
      })
  void pageAddressOpensTheApplicationAndIsCheckedForUpdates(String path) {
    client
        .get()
        .uri(path)
        .accept(MediaType.TEXT_HTML)
        .exchange()
        .expectStatus()
        .isOk()
        .expectHeader()
        .valueEquals("Cache-Control", "no-cache")
        .expectBody(String.class)
        .value(page -> assertThat(page).contains("page under test"));
  }

  @ParameterizedTest
  @CsvSource({"/sign-in/away, 503", "/sign-in/limited, 429"})
  void pageThatExplainsARefusalSaysSoToMachinesToo(String path, int status) {
    client
        .get()
        .uri(path)
        .exchange()
        .expectStatus()
        .isEqualTo(status)
        .expectBody(String.class)
        .value(page -> assertThat(page).contains("page under test"));
  }

  @Test
  void pageAnswersACheckWithoutItsText() {
    client
        .method(HttpMethod.HEAD)
        .uri("/events")
        .exchange()
        .expectStatus()
        .isOk()
        .expectHeader()
        .contentType(MediaType.TEXT_HTML);
  }

  @Test
  void faultInTheGatewayIsAProblemAndNotThePage() {
    client
        .get()
        .uri("/api/broken")
        .exchange()
        .expectStatus()
        .isEqualTo(500)
        .expectHeader()
        .contentType(MediaType.APPLICATION_PROBLEM_JSON);
  }

  @ParameterizedTest
  @ValueSource(strings = {"/dev/ui", "/elsewhere", "/events/unknown"})
  void unknownPageIsNotFoundButStillShowsTheApplication(String path) {
    client
        .get()
        .uri(path)
        .accept(MediaType.TEXT_HTML)
        .exchange()
        .expectStatus()
        .isNotFound()
        .expectHeader()
        .valueEquals("Cache-Control", "no-cache")
        .expectBody(String.class)
        .value(page -> assertThat(page).contains("page under test"));
  }

  @ParameterizedTest
  @ValueSource(
      strings = {"/api/unknown", "/actuator/env", "/internal/v1/anything", "/assets/absent.js"})
  void unknownAddressOfAMachineNeverAnswersWithThePage(String path) {
    client
        .get()
        .uri(path)
        .exchange()
        .expectBody(String.class)
        .value(body -> assertThat(String.valueOf(body)).doesNotContain("page under test"));
  }

  @Test
  void hashedAssetIsKeptByTheBrowser() {
    client
        .get()
        .uri("/assets/app-1a2b.js")
        .exchange()
        .expectStatus()
        .isOk()
        .expectHeader()
        .valueEquals("Cache-Control", "max-age=31536000, public, immutable");
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "/api/unknown",
        "/actuator/env",
        "/internal/v1/anything",
        "/assets/absent.js",
        "/elsewhere"
      })
  void unknownAddressIsNotFound(String path) {
    client.get().uri(path).exchange().expectStatus().isNotFound();
  }

  private static HttpServer fault() {
    try {
      HttpServer server =
          HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
      server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
      server.createContext("/", RoutingIT::echo);
      server.createContext(
          "/api/fault/who-asks",
          exchange ->
              answer(exchange, exchange.getRequestHeaders().get("X-Faultline-Client").toString()));
      server.createContext(
          "/api/fault/which-trace",
          exchange -> answer(exchange, exchange.getRequestHeaders().getFirst("traceparent")));
      server.createContext("/api/fault/hangs-up", HttpExchange::close);
      server.createContext("/api/fault/never-answers", exchange -> {});
      server.start();
      return server;
    } catch (IOException noPort) {
      throw new IllegalStateException(noPort);
    }
  }

  private static void echo(HttpExchange exchange) throws IOException {
    String request = new String(exchange.getRequestBody().readAllBytes(), UTF_8);
    answer(exchange, exchange.getRequestMethod() + " " + exchange.getRequestURI() + " " + request);
  }

  private static void answer(HttpExchange exchange, String text) throws IOException {
    byte[] answer = text.getBytes(UTF_8);
    exchange.getResponseHeaders().add("Content-Type", "text/plain");
    exchange.sendResponseHeaders(201, answer.length);
    exchange.getResponseBody().write(answer);
    exchange.close();
  }

  @TestConfiguration(proxyBeanMethods = false)
  static class Broken {

    @Bean
    RouterFunction<ServerResponse> broken() {
      return RouterFunctions.route()
          .GET(
              "/api/broken",
              request -> {
                throw new IllegalStateException("broken on purpose");
              })
          .build();
    }
  }
}
