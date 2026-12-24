package dev.faultline.platform.identity;

import static dev.faultline.platformtest.TestIdentity.VELDMARK;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.faultline.platformtest.LocalKeycloak;
import dev.faultline.platformtest.TestBrowser;
import java.io.IOException;
import java.net.MalformedURLException;
import java.net.URI;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.util.UriComponentsBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

class SignInIT {

  private static final JsonMapper JSON = JsonMapper.shared();
  private static final String VERIFIER = "v".repeat(64);
  private static final Duration LONGER_THAN_A_MACHINE = Duration.ofMillis(1100);
  private static JsonNode logins;

  @BeforeAll
  static void readTheLogins() throws IOException {
    logins = JSON.readTree(Files.readString(LocalKeycloak.secrets().resolve("people.json")));
  }

  @Test
  void f02T02_operatorGetsATokenWithRoleAndTenantAndNothingElse() {
    try (TestBrowser browser = new TestBrowser()) {
      JsonNode token = claims(tokens(browser, "mira.holt").get("access_token").asString());

      assertThat(token.get("tenant_id").asString()).isEqualTo(VELDMARK.toString());
      assertThat(token.get("roles")).extracting(JsonNode::asString).containsExactly("noc_operator");
      assertThat(token.get("aud").asString()).isEqualTo("faultline-api");
      assertThat(token.get("iss").asString()).isEqualTo(LocalKeycloak.issuer());
      assertThat(token.get("preferred_username").asString()).isEqualTo("mira.holt");
      assertThat(token.get("exp").asLong() - token.get("iat").asLong()).isEqualTo(300);
      assertThat(token.has("resource_access")).isFalse();
    }
  }

  @ParameterizedTest
  @CsvSource({
    "tomas.riel, noc_supervisor",
    "ines.varga, network_engineer",
    "petra.noor, tenant_admin",
    "root.platform, platform_admin"
  })
  void strongRoleIsAskedForACode(String person, String role) {
    try (TestBrowser browser = new TestBrowser()) {
      HttpResponse<String> page = password(browser, person, passwordOf(person));

      assertThat(page.statusCode()).isEqualTo(200);
      assertThat(page.body()).contains("name=\"otp\"");
      assertThat(browser.submit(page, Map.of("otp", "wrong")).statusCode()).isEqualTo(200);
    }
    try (TestBrowser browser = new TestBrowser()) {
      JsonNode token = claims(tokens(browser, person).get("access_token").asString());

      assertThat(token.get("roles")).extracting(JsonNode::asString).containsExactly(role);
      assertThat(token.has("tenant_id")).isEqualTo(!role.equals("platform_admin"));
    }
  }

  @Test
  void onlyTheAccessTokenOfKeycloakOpensAService() throws MalformedURLException {
    IdentitySettings settings =
        new IdentitySettings(
            LocalKeycloak.issuer(),
            URI.create(LocalKeycloak.issuer() + "/protocol/openid-connect/certs").toURL());
    IdentityAutoConfiguration identity = new IdentityAutoConfiguration();
    JwtDecoder service = identity.jwtDecoder(identity.signingKeys(settings), settings);
    try (TestBrowser browser = new TestBrowser()) {
      JsonNode tokens = tokens(browser, "mira.holt");

      assertThat(
              service.decode(tokens.get("access_token").asString()).getClaimAsString("tenant_id"))
          .isEqualTo(VELDMARK.toString());
      for (String other : List.of("id_token", "refresh_token")) {
        assertThatThrownBy(() -> service.decode(tokens.get(other).asString()))
            .as(other)
            .isInstanceOf(BadJwtException.class);
      }
    }
  }

  @Test
  void replayGetsATokenForTheInternalEndpointsAndNothingElse() throws IOException {
    try (TestBrowser browser = new TestBrowser()) {
      HttpResponse<String> answer =
          browser.post(
              LocalKeycloak.issuer() + "/protocol/openid-connect/token",
              Map.of(
                  "grant_type",
                  "client_credentials",
                  "client_id",
                  "faultline-replay",
                  "client_secret",
                  Files.readString(LocalKeycloak.secrets().resolve("keycloak_replay_client"))),
              Map.of());
      JsonNode token = claims(JSON.readTree(answer.body()).get("access_token").asString());

      assertThat(token.get("aud").asString()).isEqualTo("faultline-internal");
      assertThat(token.has("resource_access")).isFalse();
      assertThat(token.get("roles"))
          .extracting(JsonNode::asString)
          .containsExactly("platform_admin");
      assertThat(token.has("tenant_id")).isFalse();
      assertThat(token.get("typ").asString()).isEqualTo("Bearer");
    }
  }

  @ParameterizedTest
  @CsvSource({"admin-cli, ", "faultline-web, secret"})
  void passwordAloneNeverGivesAToken(String client, String secret) {
    try (TestBrowser browser = new TestBrowser()) {
      Map<String, String> form =
          new HashMap<>(
              Map.of(
                  "grant_type",
                  "password",
                  "client_id",
                  client,
                  "username",
                  "mira.holt",
                  "password",
                  passwordOf("mira.holt")));
      if (secret != null) {
        form.put("client_secret", LocalKeycloak.GATEWAY_SECRET);
      }

      assertThat(
              browser
                  .post(LocalKeycloak.issuer() + "/protocol/openid-connect/token", form, Map.of())
                  .statusCode())
          .isBetween(400, 401);
    }
  }

  @Test
  void secondStartKeepsTheLoginsAndALostOneIsMadeAgain() throws IOException {
    Path file = LocalKeycloak.secrets().resolve("people.json");
    String before = Files.readString(file);
    LocalKeycloak.makePeople();
    assertThat(JSON.readTree(Files.readString(file))).isEqualTo(JSON.readTree(before));
    assertThat(Files.getPosixFilePermissions(file))
        .isEqualTo(PosixFilePermissions.fromString("rw-------"));

    String person = "julian.aske";
    String lost = passwordOf(person);
    Files.writeString(file, JSON.writeValueAsString(((ObjectNode) logins).without(person)));
    LocalKeycloak.makePeople();
    readTheLogins();

    assertThat(passwordOf(person)).isNotEqualTo(lost);
    try (TestBrowser browser = new TestBrowser()) {
      assertThat(claims(tokens(browser, person).get("access_token").asString()).get("roles"))
          .extracting(JsonNode::asString)
          .containsExactly("auditor");
    }
  }

  @Test
  void refreshTokenWorksOnce() {
    try (TestBrowser browser = new TestBrowser()) {
      String first = tokens(browser, "oskar.lind").get("refresh_token").asString();

      assertThat(refresh(browser, first).statusCode()).isEqualTo(200);
      assertThat(refresh(browser, first).statusCode()).isEqualTo(400);
    }
  }

  @Test
  void fifthWrongPasswordLocksTheLoginAndTheFourthDoesNot() throws InterruptedException {
    assertThat(afterWrongPasswords(4)).isEqualTo(302);
    assertThat(afterWrongPasswords(5)).isEqualTo(200);
  }

  private static int afterWrongPasswords(int times) throws InterruptedException {
    String person = "dario.pinho";
    for (int time = 0; time < times; time++) {
      try (TestBrowser browser = new TestBrowser()) {
        assertThat(password(browser, person, "wrong password").statusCode()).isEqualTo(200);
      }
      Thread.sleep(LONGER_THAN_A_MACHINE);
    }
    try (TestBrowser browser = new TestBrowser()) {
      return password(browser, person, passwordOf(person)).statusCode();
    }
  }

  @Test
  void codeForAnotherAddressOrWithoutAProofIsRefused() {
    try (TestBrowser browser = new TestBrowser()) {
      assertThat(browser.get(start("http://evil.example/login/callback", true)).statusCode())
          .isEqualTo(400);
      assertThat(browser.get(start(callback(), false)).headers().firstValue("Location"))
          .hasValueSatisfying(address -> assertThat(address).contains("error=invalid_request"));
    }
  }

  private static String passwordOf(String person) {
    return logins.get(person).get("password").asString();
  }

  private static JsonNode tokens(TestBrowser browser, String person) {
    HttpResponse<String> answer = password(browser, person, passwordOf(person));
    if (logins.get(person).has("seed")) {
      String seed = logins.get(person).get("seed").asString();
      answer = browser.submit(answer, Map.of("otp", TestBrowser.oneTimeCode(seed)));
    }
    assertThat(answer.statusCode()).as(answer.body()).isEqualTo(302);
    String code =
        UriComponentsBuilder.fromUriString(TestBrowser.target(answer))
            .build()
            .getQueryParams()
            .getFirst("code");
    Map<String, String> exchange =
        Map.of(
            "grant_type",
            "authorization_code",
            "code",
            code,
            "redirect_uri",
            callback(),
            "code_verifier",
            VERIFIER);
    return JSON.readTree(post(browser, exchange).body());
  }

  private static HttpResponse<String> refresh(TestBrowser browser, String token) {
    return post(browser, Map.of("grant_type", "refresh_token", "refresh_token", token));
  }

  private static HttpResponse<String> post(TestBrowser browser, Map<String, String> fields) {
    Map<String, String> form = new HashMap<>(fields);
    form.put("client_id", "faultline-web");
    form.put("client_secret", LocalKeycloak.GATEWAY_SECRET);
    return browser.post(LocalKeycloak.issuer() + "/protocol/openid-connect/token", form, Map.of());
  }

  private static HttpResponse<String> password(
      TestBrowser browser, String person, String password) {
    return browser.submit(
        browser.get(start(callback(), true)), Map.of("username", person, "password", password));
  }

  private static String callback() {
    return LocalKeycloak.gatewayAddress() + "/login/callback";
  }

  private static String start(String callback, boolean withProof) {
    var query = new LinkedMultiValueMap<String, String>();
    query.setAll(
        Map.of(
            "client_id", "faultline-web",
            "response_type", "code",
            "scope", "openid profile",
            "state", UUID.randomUUID().toString(),
            "redirect_uri", callback));
    if (withProof) {
      query.setAll(Map.of("code_challenge", challenge(), "code_challenge_method", "S256"));
    }
    return UriComponentsBuilder.fromUriString(
            LocalKeycloak.issuer() + "/protocol/openid-connect/auth")
        .queryParams(query)
        .encode()
        .build()
        .toUriString();
  }

  private static String challenge() {
    try {
      byte[] digest =
          MessageDigest.getInstance("SHA-256").digest(VERIFIER.getBytes(StandardCharsets.US_ASCII));
      return Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
    } catch (NoSuchAlgorithmException missing) {
      throw new IllegalStateException(missing);
    }
  }

  private static JsonNode claims(String token) {
    return JSON.readTree(Base64.getUrlDecoder().decode(token.split("\\.")[1]));
  }
}
