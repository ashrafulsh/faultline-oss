package dev.faultline.gateway.adapter.session;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;

import dev.faultline.platformtest.LocalKeycloak;
import dev.faultline.platformtest.TestBrowser;
import io.micrometer.core.instrument.MeterRegistry;
import java.io.IOException;
import java.net.Socket;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.security.oauth2.core.OAuth2RefreshToken;
import org.springframework.session.Session;
import org.springframework.web.util.UriComponentsBuilder;
import tools.jackson.databind.JsonNode;

class GatewaySessionIT extends SignedInPeople {

  private static final String EVENTS = GATEWAY + "/api/fault/v1/slice-events";

  @Autowired private MeterRegistry metrics;

  @Test
  void f02T02_loginGivesRoleTenantAndPermissionsAndKeepsTheTokensAwayFromTheBrowser() {
    try (TestBrowser browser = new TestBrowser()) {
      signIn(browser, "mira.holt", "/events");
      JsonNode session = session(browser);

      assertThat(session.at("/user/name").asString()).isEqualTo("Mira Holt");
      assertThat(session.at("/user/roles"))
          .extracting(JsonNode::asString)
          .containsExactly("noc_operator");
      assertThat(session.at("/tenant/slug").asString()).isEqualTo("veldmark");
      assertThat(session.at("/tenant/zone").asString()).isEqualTo("Europe/Copenhagen");
      assertThat(session.at("/permissions"))
          .extracting(JsonNode::asString)
          .contains("alarm:ack", "ticket:close")
          .doesNotContain("tenant-setting:manage", "alarm:force-clear");
      assertThat(session.at("/idleSeconds").asInt()).isEqualTo(1800);
      assertThat(session.at("/endsInSeconds").asLong()).isBetween(8 * 3600L - 120, 8 * 3600L);

      String access = tokensOf(browser).getAccessToken().getTokenValue();
      assertThat(browser.seen())
          .filteredOn(answer -> answer.uri().getPort() == LocalKeycloak.GATEWAY_PORT)
          .isNotEmpty()
          .allSatisfy(
              answer ->
                  assertThat(answer.body() + answer.headers().map())
                      .doesNotContain(access)
                      .doesNotContain(LocalKeycloak.GATEWAY_SECRET));
    }
  }

  @Test
  void platformAdministratorHasNoTenant() {
    try (TestBrowser browser = new TestBrowser()) {
      signIn(browser, "root.platform", "/");
      JsonNode session = session(browser);

      assertThat(session.get("tenant").isNull()).isTrue();
      assertThat(session.at("/permissions"))
          .extracting(JsonNode::asString)
          .containsExactlyInAnyOrder("quarantine:manage", "audit:read", "tenant:manage");
    }
  }

  @Test
  void f02T06_cookieIsLockedAndItsIdChangesAtLogin() {
    try (TestBrowser browser = new TestBrowser()) {
      browser.get(GATEWAY + "/login");
      String before = browser.cookies().get("FLSESSION");
      HttpResponse<String> arrived = signIn(browser, "mira.holt", "/events");

      assertThat(before).isNotNull();
      assertThat(browser.cookies().get("FLSESSION")).isNotNull().isNotEqualTo(before);
      assertThat(arrived.headers().firstValue("Set-Cookie"))
          .hasValueSatisfying(
              cookie ->
                  assertThat(cookie)
                      .startsWith("FLSESSION=")
                      .contains("; Path=/;", "; HttpOnly", "; Secure", "; SameSite=Lax"));
      try (TestBrowser other = new TestBrowser()) {
        other.cookies().put("FLSESSION", before);
        assertThat(other.get(GATEWAY + "/api/session").statusCode()).isEqualTo(401);
      }
    }
  }

  @ParameterizedTest
  @CsvSource({
    "/noc/alarms?severity=critical, /noc/alarms?severity=critical",
    "//evil.example, /",
    "https://evil.example, /"
  })
  void f02T01_loginLeadsBackToThePageAndNeverElsewhere(String asked, String reached) {
    try (TestBrowser browser = new TestBrowser()) {
      assertThat(
              signIn(browser, "mira.holt", URLEncoder.encode(asked, UTF_8))
                  .headers()
                  .firstValue("Location"))
          .hasValue(reached);
    }
  }

  @Test
  void f02T06_logoutEndsTheSessionHereAndInKeycloak() {
    try (TestBrowser browser = new TestBrowser()) {
      signIn(browser, "mira.holt", "/");
      String cookie = browser.cookies().get("FLSESSION");
      String token = session(browser).get("csrfToken").asString();
      OAuth2RefreshToken login = Objects.requireNonNull(tokensOf(browser).getRefreshToken());

      assertThat(logout(browser, token).statusCode()).isEqualTo(204);

      browser.cookies().put("FLSESSION", cookie);
      HttpResponse<String> afterwards = browser.get(GATEWAY + "/api/session");
      assertThat(afterwards.statusCode()).isEqualTo(401);
      assertThat(codeOf(afterwards)).isEqualTo("unauthenticated");
      assertThat(
              browser
                  .post(
                      LocalKeycloak.issuer() + "/protocol/openid-connect/token",
                      Map.of(
                          "grant_type",
                          "refresh_token",
                          "refresh_token",
                          login.getTokenValue(),
                          "client_id",
                          "faultline-web",
                          "client_secret",
                          LocalKeycloak.GATEWAY_SECRET),
                      Map.of())
                  .statusCode())
          .isEqualTo(400);
    }
  }

  @Test
  void f02T06_sessionThatRestedFor31MinutesHasEnded() {
    try (TestBrowser browser = new TestBrowser()) {
      signIn(browser, "mira.holt", "/");
      session(browser);
      rest(browser, Duration.ofMinutes(29));
      session(browser);
      rest(browser, Duration.ofMinutes(31));

      assertThat(browser.get(GATEWAY + "/api/session").statusCode()).isEqualTo(401);
    }
  }

  private void rest(TestBrowser browser, Duration time) {
    Session session = Objects.requireNonNull(sessions.findById(sessionOf(browser)));
    session.setLastAccessedTime(Instant.now().minus(time));
    sessions.save(session);
  }

  @Test
  void f02T05_changeWithTheCookieNeedsTheTokenOfThePage() {
    try (TestBrowser browser = new TestBrowser()) {
      signIn(browser, "mira.holt", "/");
      String token = session(browser).get("csrfToken").asString();
      for (Map<String, String> headers :
          List.of(Map.<String, String>of(), Map.of("X-CSRF-Token", "rubbish"))) {
        HttpResponse<String> refused = browser.post(EVENTS, Map.of(), headers);
        assertThat(refused.statusCode()).isEqualTo(403);
        assertThat(codeOf(refused)).isEqualTo("csrf");
        assertThat(logout(browser, headers.get("X-CSRF-Token")).statusCode()).isEqualTo(403);
      }
      assertThat(ARRIVED).isEmpty();
      session(browser);

      assertThat(browser.post(EVENTS, Map.of(), Map.of("X-CSRF-Token", token)).statusCode())
          .isEqualTo(204);
    }
  }

  @Test
  void serviceGetsTheTokenAndNeitherTheCookieNorThePageToken() {
    try (TestBrowser browser = new TestBrowser()) {
      signIn(browser, "mira.holt", "/");
      String token = session(browser).get("csrfToken").asString();
      browser.post(
          EVENTS, Map.of(), Map.of("X-CSRF-Token", token, "x-faultline-client", "192.0.2.66"));

      assertThat(ARRIVED).hasSize(1);
      assertThat(ARRIVED.getFirst().get("X-faultline-client")).containsExactly("127.0.0.1");
      assertThat(ARRIVED.getFirst()).doesNotContainKeys("Cookie", "X-csrf-token");
      JsonNode claims = claims(bearer(ARRIVED.getFirst()));
      assertThat(claims.get("preferred_username").asString()).isEqualTo("mira.holt");
      assertThat(claims.get("aud").asString()).isEqualTo("faultline-api");
    }
  }

  @Test
  void withoutALoginNothingPasses() {
    try (TestBrowser browser = new TestBrowser()) {
      for (String path : List.of("/api/session", "/api/fault/v1/slice-events", "/api/unknown")) {
        HttpResponse<String> refused = browser.get(GATEWAY + path);
        assertThat(refused.statusCode()).as(path).isEqualTo(401);
        assertThat(codeOf(refused)).isEqualTo("unauthenticated");
        assertThat(refused.headers().map()).doesNotContainKey("set-cookie");
      }
      assertThat(ARRIVED).isEmpty();
    }
  }

  @Test
  void ownTokenPassesUntouchedAndNeedsNoSession() {
    try (TestBrowser browser = new TestBrowser()) {
      Map<String, String> own = Map.of(HttpHeaders.AUTHORIZATION, "Bearer of.a.program");

      assertThat(browser.post(EVENTS, Map.of(), own).statusCode()).isEqualTo(204);
      assertThat(bearer(ARRIVED.getFirst())).isEqualTo("of.a.program");
      assertThat(browser.get(GATEWAY + "/api/session", own).statusCode()).isEqualTo(401);
      assertThat(browser.cookies()).isEmpty();
    }
  }

  @Test
  void cookieAndOwnTokenTogetherAreRefused() {
    try (TestBrowser browser = new TestBrowser()) {
      signIn(browser, "mira.holt", "/");
      HttpResponse<String> refused =
          browser.get(EVENTS, Map.of(HttpHeaders.AUTHORIZATION, "Bearer of.somebody.else"));

      assertThat(refused.statusCode()).isEqualTo(400);
      assertThat(codeOf(refused)).isEqualTo("two-sign-ins");
      assertThat(ARRIVED).isEmpty();
    }
  }

  @Test
  void tokenThatEndsSoonIsRenewedOnceForAllTabs() throws InterruptedException {
    try (TestBrowser browser = new TestBrowser()) {
      signIn(browser, "mira.holt", "/");
      for (Duration left : List.of(Duration.ofSeconds(50), Duration.ofSeconds(-5))) {
        accessTokenEndsIn(browser, left);
        String old = tokensOf(browser).getAccessToken().getTokenValue();
        ARRIVED.clear();

        assertThat(atOnce(12, () -> browser.get(EVENTS)))
            .extracting(HttpResponse::statusCode)
            .containsOnly(204);

        String renewed = tokensOf(browser).getAccessToken().getTokenValue();
        assertThat(renewed).isNotEqualTo(old);
        assertThat(ARRIVED.stream().map(GatewaySessionIT::bearer).collect(Collectors.toSet()))
            .isSubsetOf(left.isNegative() ? List.of(renewed) : List.of(renewed, old));
        assertThat(claims(renewed).get("preferred_username").asString()).isEqualTo("mira.holt");
      }
    }
  }

  @Test
  void loginThatKeycloakEndedIsAskedForAgain() {
    try (TestBrowser browser = new TestBrowser()) {
      signIn(browser, "mira.holt", "/");
      accessTokenEndsIn(browser, Duration.ofSeconds(20));
      replaceTokens(
          browser,
          tokensOf(browser).getAccessToken(),
          new OAuth2RefreshToken("used.up.already", Instant.now()));
      String key = "fl:sess:sessions:" + sessionOf(browser);
      assertThat(redis.hasKey(key)).isTrue();

      assertThat(browser.get(EVENTS).statusCode()).isEqualTo(401);
      assertThat(redis.hasKey(key)).isFalse();
    }
  }

  @Test
  void storedSessionIsUnreadableAndASpoiltOneOnlyEnds() {
    try (TestBrowser browser = new TestBrowser()) {
      signIn(browser, "mira.holt", "/");
      String key = "fl:sess:sessions:" + sessionOf(browser);
      Map<Object, Object> stored = redis.opsForHash().entries(key);

      assertThat(stored).hasSizeGreaterThan(3);
      assertThat(stored.toString()).doesNotContain("eyJ", "mira", "Veldmark", "java.");
      assertThat(redis.getExpire(key)).isBetween(1700L, 2100L);

      redis.opsForHash().put(key, "sessionAttr:" + AccessTokens.TOKENS, "spoilt");
      assertThat(browser.get(GATEWAY + "/api/session").statusCode()).isEqualTo(401);
      assertThat(redis.hasKey(key)).isFalse();

      signIn(browser, "mira.holt", "/");
      redis.opsForHash().delete("fl:sess:sessions:" + sessionOf(browser), "creationTime");
      assertThat(browser.get(GATEWAY + "/api/session").statusCode()).isEqualTo(401);
    }
  }

  @Test
  void theNameOfAStoredSessionIsNoCookie() {
    try (TestBrowser browser = new TestBrowser();
        TestBrowser reader = new TestBrowser()) {
      signIn(browser, "mira.holt", "/");
      String id = sessionOf(browser);

      for (String forged : List.of(id, id + ".", id + "." + "A".repeat(43))) {
        reader
            .cookies()
            .put("FLSESSION", Base64.getEncoder().encodeToString(forged.getBytes(UTF_8)));
        assertThat(reader.get(GATEWAY + "/api/session").statusCode()).as(forged).isEqualTo(401);
      }
      session(browser);
    }
  }

  @Test
  void secondLoginBeginsANewSessionForWhoeverComes() {
    try (TestBrowser browser = new TestBrowser()) {
      signIn(browser, "mira.holt", "/");
      String first = "fl:sess:sessions:" + sessionOf(browser);

      signIn(browser, "mira.holt", "/");
      assertThat(redis.hasKey(first)).isFalse();
      String second = "fl:sess:sessions:" + sessionOf(browser);

      signIn(browser, "dario.pinho", "/");
      assertThat(redis.hasKey(second)).isFalse();
      assertThat(session(browser).at("/tenant/slug").asString()).isEqualTo("ostrel");
    }
  }

  @ParameterizedTest
  @ValueSource(strings = {"/login", "/%6Cogin"})
  void anotherSiteCannotSignAPersonOut(String address) {
    try (TestBrowser browser = new TestBrowser()) {
      signIn(browser, "mira.holt", "/");
      String cookie = browser.cookies().get("FLSESSION");

      browser.get(GATEWAY + address, Map.of("Sec-Fetch-Site", "cross-site"));

      assertThat(browser.cookies().get("FLSESSION")).isEqualTo(cookie);
      session(browser);
    }
  }

  @Test
  void f02_oneSessionMayNotFloodTheServicesAndAnotherOneIsNotHeldUp() throws InterruptedException {
    try (TestBrowser busy = new TestBrowser();
        TestBrowser other = new TestBrowser()) {
      signIn(busy, "mira.holt", "/");
      signIn(other, "mira.holt", "/");
      List<HttpResponse<String>> answers = atOnce(150, () -> busy.get(EVENTS));
      List<HttpResponse<String>> refused =
          answers.stream().filter(answer -> answer.statusCode() == 429).toList();

      assertThat(answers).extracting(HttpResponse::statusCode).containsOnly(204, 429);
      assertThat(answers.size() - refused.size()).isBetween(60, 120);
      assertThat(refused)
          .allSatisfy(
              answer -> {
                assertThat(codeOf(answer)).isEqualTo("too-many-requests");
                assertThat(answer.headers().firstValue("Retry-After")).hasValue("1");
                assertThat(answer.headers().firstValue("X-Content-Type-Options"))
                    .hasValue("nosniff");
              });
      assertThat(other.get(EVENTS).statusCode()).isEqualTo(204);
    }
  }

  @Test
  void f02_eleventhLoginOfAMinuteHasToWait() {
    try (TestBrowser browser = new TestBrowser()) {
      for (int time = 0; time < 10; time++) {
        assertThat(TestBrowser.target(browser.get(GATEWAY + "/login")))
            .startsWith(LocalKeycloak.issuer());
      }
      assertThat(TestBrowser.target(browser.get(GATEWAY + "/login?returnTo=/events")))
          .isEqualTo(GATEWAY + "/sign-in/limited?returnTo=%2Fevents");
    }
  }

  @Test
  void bodyThatIsTooLongOrHidesItsLengthIsRefused() {
    try (TestBrowser browser = new TestBrowser()) {
      Map<String, String> own = Map.of(HttpHeaders.AUTHORIZATION, "Bearer of.a.program");
      String most = "x".repeat(1024 * 1024 - "text=".length());

      assertThat(browser.post(EVENTS, Map.of("text", most), own).statusCode()).isEqualTo(204);
      HttpResponse<String> refused = browser.post(EVENTS, Map.of("text", most + "x"), own);
      assertThat(refused.statusCode()).isEqualTo(413);
      assertThat(codeOf(refused)).isEqualTo("content-too-large");
      assertThat(browser.stream(EVENTS, "text", own).statusCode()).isEqualTo(411);
      assertThat(ARRIVED).hasSize(1);
    }
  }

  @Test
  void onlyAFileForTheInventoryMayBeLarger() throws IOException {
    try (TestBrowser browser = new TestBrowser()) {
      Map<String, String> own = Map.of(HttpHeaders.AUTHORIZATION, "Bearer of.a.program");
      String files = GATEWAY + "/api/inventory/v1/imports";
      Map<String, String> large = Map.of("text", "x".repeat(3 * 512 * 1024));

      assertThat(browser.post(files, large, own).statusCode()).isNotEqualTo(413);
      assertThat(announced("/api/inventory/v1/imports", 10 * 1024 * 1024 + 1))
          .startsWith("HTTP/1.1 413")
          .contains("10 MiB");
      assertThat(browser.post(files + "/x", large, own).statusCode()).isEqualTo(413);
    }
  }

  private static String announced(String path, long length) throws IOException {
    URI gateway = URI.create(GATEWAY);
    try (Socket socket = new Socket(gateway.getHost(), gateway.getPort())) {
      socket.setSoTimeout(10_000);
      String head =
          "POST %s HTTP/1.1\r\nHost: %s\r\nAuthorization: Bearer of.a.program\r\nContent-Type: text/csv\r\nContent-Length: %d\r\nConnection: close\r\n\r\n"
              .formatted(path, gateway.getAuthority(), length);
      socket.getOutputStream().write(head.getBytes(StandardCharsets.US_ASCII));
      return new String(socket.getInputStream().readNBytes(4096), StandardCharsets.UTF_8);
    }
  }

  @ParameterizedTest
  @ValueSource(strings = {"/", "/api/session", "/assets/app-1a2b.js", "/login", "/elsewhere"})
  void everyAnswerCarriesTheSafetyHeaders(String path) {
    try (TestBrowser browser = new TestBrowser()) {
      Map<String, List<String>> headers = browser.get(GATEWAY + path).headers().map();

      assertThat(headers)
          .containsEntry(
              "content-security-policy",
              List.of(
                  "default-src 'self'; frame-ancestors 'none'; object-src 'none'; base-uri 'self';"
                      + " style-src 'self' 'unsafe-inline'"))
          .containsEntry("x-content-type-options", List.of("nosniff"))
          .containsEntry("referrer-policy", List.of("same-origin"));
    }
  }

  @Test
  void loginThatWasGivenUpEndsOnAPageAndIsCounted() {
    try (TestBrowser browser = new TestBrowser()) {
      double before = counted("failed");
      String state =
          UriComponentsBuilder.fromUriString(
                  TestBrowser.target(browser.get(GATEWAY + "/login?returnTo=/events")))
              .build()
              .getQueryParams()
              .getFirst("state");
      HttpResponse<String> answer =
          browser.get(GATEWAY + "/login/callback?error=access_denied&state=" + state);

      assertThat(TestBrowser.target(answer))
          .isEqualTo(GATEWAY + "/sign-in/failed?returnTo=%2Fevents");
      assertThat(counted("failed")).isEqualTo(before + 1);
    }
  }

  @Test
  void codeOfAnotherBrowserOpensNothing() {
    try (TestBrowser thief = new TestBrowser();
        TestBrowser victim = new TestBrowser()) {
      double before = counted("success");
      signIn(thief, "mira.holt", "/");
      String used =
          thief.seen().stream()
              .map(answer -> answer.uri().toString())
              .filter(address -> address.contains("/login/callback?"))
              .findFirst()
              .orElseThrow();

      assertThat(TestBrowser.target(victim.get(used))).contains("/sign-in/failed");
      assertThat(victim.get(GATEWAY + "/api/session").statusCode()).isEqualTo(401);
      assertThat(TestBrowser.target(thief.get(used))).isEqualTo(GATEWAY + "/");
      session(thief);
      assertThat(counted("success")).isEqualTo(before + 1);
    }
  }

  @Test
  void pictureOnAnotherSiteCannotStartALogin() {
    try (TestBrowser browser = new TestBrowser()) {
      assertThat(browser.get(GATEWAY + "/login", Map.of("Sec-Fetch-Dest", "image")).statusCode())
          .isEqualTo(403);
      assertThat(browser.cookies()).isEmpty();
      assertThat(browser.get(GATEWAY + "/login", Map.of("Sec-Fetch-Dest", "document")).statusCode())
          .isEqualTo(302);
    }
  }

  @Test
  void loginWrittenInAnotherWayIsCheckedAndCountedLikeEveryOther() {
    try (TestBrowser browser = new TestBrowser()) {
      String login = GATEWAY + "/%6Cogin";
      assertThat(browser.get(login, Map.of("Sec-Fetch-Dest", "image")).statusCode()).isEqualTo(403);
      assertThat(browser.cookies()).isEmpty();
      assertThat(
              IntStream.rangeClosed(1, 11)
                  .mapToObj(number -> browser.get(login))
                  .map(TestBrowser::target)
                  .anyMatch(place -> place.contains("/sign-in/limited")))
          .isTrue();
    }
  }

  private double counted(String result) {
    return metrics.counter(LoginPages.METRIC, "result", result).count();
  }

  private static HttpResponse<String> logout(TestBrowser browser, String token) {
    return browser.post(
        GATEWAY + "/logout", Map.of(), token == null ? Map.of() : Map.of("X-CSRF-Token", token));
  }

  private static String bearer(Map<String, List<String>> headers) {
    return headers.get("Authorization").getFirst().substring("Bearer ".length());
  }

  private static JsonNode claims(String token) {
    return JSON.readTree(Base64.getUrlDecoder().decode(token.split("\\.")[1]));
  }

  private static <T> List<T> atOnce(int times, Callable<T> call) throws InterruptedException {
    try (var threads = Executors.newVirtualThreadPerTaskExecutor()) {
      return threads.invokeAll(IntStream.range(0, times).mapToObj(number -> call).toList()).stream()
          .flatMap(GatewaySessionIT::result)
          .toList();
    }
  }

  private static <T> Stream<T> result(Future<T> done) {
    try {
      return Stream.of(done.get());
    } catch (InterruptedException | ExecutionException failed) {
      throw new IllegalStateException(failed);
    }
  }
}
