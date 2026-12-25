package dev.faultline.gateway.adapter.session;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import dev.faultline.gateway.GatewayServices;
import dev.faultline.platformtest.LocalKeycloak;
import dev.faultline.platformtest.TestBrowser;
import dev.faultline.platformtest.TestIdentity;
import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.core.OAuth2AccessToken.TokenType;
import org.springframework.security.oauth2.core.OAuth2RefreshToken;
import org.springframework.session.Session;
import org.springframework.session.SessionRepository;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(webEnvironment = WebEnvironment.DEFINED_PORT)
@ContextConfiguration(initializers = GatewayServices.class)
abstract class SignedInPeople {

  static final JsonMapper JSON = JsonMapper.shared();
  static final String GATEWAY = LocalKeycloak.gatewayAddress();
  static final List<Map<String, List<String>>> ARRIVED = new CopyOnWriteArrayList<>();

  static final Map<String, String> TENANTS =
      Map.of(
          TestIdentity.VELDMARK.toString(),
          tenant(TestIdentity.VELDMARK, "veldmark", "Veldmark Telecom", "Europe/Copenhagen"),
          TestIdentity.OSTREL.toString(),
          tenant(TestIdentity.OSTREL, "ostrel", "Ostrel Fiber", "Europe/Lisbon"));

  static volatile boolean inventoryAway;

  private static final HttpServer SERVICES = services();

  @Autowired StringRedisTemplate redis;
  SessionRepository<Session> sessions;

  @Autowired
  @SuppressWarnings("unchecked")
  void use(SessionRepository<?> stored) {
    sessions = (SessionRepository<Session>) stored;
  }

  @DynamicPropertySource
  static void pointAtTheStub(DynamicPropertyRegistry settings) {
    String address = "127.0.0.1:" + SERVICES.getAddress().getPort();
    settings.add("FAULT_ADDRESS", () -> address);
    settings.add("INVENTORY_ADDRESS", () -> address);
  }

  @BeforeEach
  void forgetEarlierLogins() {
    redis.delete("fl:rl:login:127.0.0.1");
    ARRIVED.clear();
    inventoryAway = false;
  }

  static HttpResponse<String> signIn(TestBrowser browser, String person, String returnTo) {
    JsonNode login = logins().get(person);
    HttpResponse<String> form =
        browser.follow(
            browser.get(
                GATEWAY + "/login?returnTo=" + returnTo, Map.of("Sec-Fetch-Site", "same-origin")));
    HttpResponse<String> answer =
        browser.submit(
            form, Map.of("username", person, "password", login.get("password").asString()));
    if (login.has("seed")) {
      answer =
          browser.submit(
              answer, Map.of("otp", TestBrowser.oneTimeCode(login.get("seed").asString())));
    }
    assertThat(answer.statusCode()).as(answer.body()).isEqualTo(302);
    return browser.get(TestBrowser.target(answer));
  }

  static JsonNode session(TestBrowser browser) {
    HttpResponse<String> answer = browser.get(GATEWAY + "/api/session");
    assertThat(answer.statusCode()).as(answer.body()).isEqualTo(200);
    return JSON.readTree(answer.body());
  }

  static String codeOf(HttpResponse<String> answer) {
    assertThat(answer.headers().firstValue("Content-Type")).hasValue("application/problem+json");
    return JSON.readTree(answer.body()).get("code").asString();
  }

  static String sessionOf(TestBrowser browser) {
    String cookie =
        new String(Base64.getDecoder().decode(browser.cookies().get("FLSESSION")), UTF_8);
    return cookie.substring(0, cookie.lastIndexOf('.'));
  }

  OAuth2AuthorizedClient tokensOf(TestBrowser browser) {
    Session session = Objects.requireNonNull(sessions.findById(sessionOf(browser)));
    return Objects.requireNonNull(session.getAttribute(AccessTokens.TOKENS));
  }

  void accessTokenEndsIn(TestBrowser browser, Duration left) {
    Instant now = Instant.now();
    OAuth2AuthorizedClient held = tokensOf(browser);
    replaceTokens(
        browser,
        new OAuth2AccessToken(
            TokenType.BEARER,
            held.getAccessToken().getTokenValue(),
            now.minus(Duration.ofHours(1)),
            now.plus(left)),
        Objects.requireNonNull(held.getRefreshToken()));
  }

  void replaceTokens(TestBrowser browser, OAuth2AccessToken access, OAuth2RefreshToken refresh) {
    Session session = Objects.requireNonNull(sessions.findById(sessionOf(browser)));
    OAuth2AuthorizedClient held = Objects.requireNonNull(session.getAttribute(AccessTokens.TOKENS));
    session.setAttribute(
        AccessTokens.TOKENS,
        new OAuth2AuthorizedClient(
            held.getClientRegistration(), held.getPrincipalName(), access, refresh));
    sessions.save(session);
  }

  private static JsonNode logins() {
    try {
      return JSON.readTree(Files.readString(LocalKeycloak.secrets().resolve("people.json")));
    } catch (IOException missing) {
      throw new UncheckedIOException(missing);
    }
  }

  private static String tenant(UUID id, String slug, String name, String zone) {
    return JSON.writeValueAsString(
        Map.of("id", id, "slug", slug, "name", name, "zone", zone, "status", "ACTIVE"));
  }

  private static void ownTenant(HttpExchange exchange) throws IOException {
    String token = exchange.getRequestHeaders().getFirst("Authorization").split("[.]")[1];
    String tenant = JSON.readTree(Base64.getUrlDecoder().decode(token)).get("tenant_id").asString();
    byte[] answer = TENANTS.get(tenant).getBytes(UTF_8);
    exchange.getResponseHeaders().add("Content-Type", "application/json");
    exchange.sendResponseHeaders(inventoryAway ? 503 : 200, answer.length);
    exchange.getResponseBody().write(answer);
    exchange.close();
  }

  private static HttpServer services() {
    try {
      HttpServer server =
          HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
      server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
      server.createContext("/api/inventory/v1/tenant", SignedInPeople::ownTenant);
      server.createContext(
          "/",
          exchange -> {
            ARRIVED.add(Map.copyOf(exchange.getRequestHeaders()));
            exchange.getRequestBody().transferTo(OutputStream.nullOutputStream());
            exchange.sendResponseHeaders(204, -1);
            exchange.close();
          });
      server.start();
      return server;
    } catch (IOException noPort) {
      throw new UncheckedIOException(noPort);
    }
  }
}
