package dev.faultline.platform.identity;

import static dev.faultline.platformtest.TestIdentity.OSTREL;
import static dev.faultline.platformtest.TestIdentity.VELDMARK;
import static org.assertj.core.api.Assertions.assertThat;

import dev.faultline.platform.tenancy.ProbeServices;
import dev.faultline.platform.tenancy.Tenant;
import dev.faultline.platform.tenancy.TenantContext;
import dev.faultline.platformtest.LocalService;
import dev.faultline.platformtest.TestIdentity;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.IntStream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureRestTestClient;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.web.servlet.client.RestTestClient;
import org.springframework.test.web.servlet.client.RestTestClient.ResponseSpec;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@AutoConfigureRestTestClient
@ContextConfiguration(initializers = ProbeServices.class)
class IdentityIT {

  private static final TestIdentity PEOPLE = TestIdentity.shared();

  @Autowired private RestTestClient client;
  @Autowired private JdbcClient database;
  @Autowired private TransactionTemplate transaction;

  @Value("${spring.datasource.url}")
  private String url;

  @Value("${postgres_fault_owner}")
  private String ownerPassword;

  @AfterEach
  void everybodyIsActiveAgain() {
    LocalService.POSTGRES.resume();
    suspend(false);
  }

  @Test
  void theTokenNamesTheTenant() {
    sees(get("/probe/anybody", PEOPLE.staff(VELDMARK, "noc_operator")), VELDMARK);
    sees(get("/probe/anybody", PEOPLE.staff(OSTREL, "noc_operator")), OSTREL);
  }

  @Test
  void f02T07_tokenThatIsNotOursOpensNothing() {
    Map<String, Object> veldmark = Map.of("tenant_id", VELDMARK.toString());
    long now = Instant.now().getEpochSecond();
    List<String> bad =
        List.of(
            PEOPLE.unsigned(veldmark),
            PEOPLE.signedByAStranger(veldmark),
            PEOPLE.token(Map.of("tenant_id", VELDMARK.toString(), "aud", "account")),
            PEOPLE.token(Map.of("tenant_id", VELDMARK.toString(), "iss", "http://evil.example")),
            PEOPLE.token(Map.of("tenant_id", VELDMARK.toString(), "exp", now - 31)),
            PEOPLE.token(Map.of("tenant_id", VELDMARK.toString(), "nbf", now + 60)),
            PEOPLE.token(Map.of("tenant_id", VELDMARK.toString(), "typ", "ID")),
            PEOPLE.thatNeverEnds(veldmark),
            PEOPLE.staff(VELDMARK, "noc_operator").replaceFirst("\\.[^.]+\\.", ".e30."),
            "rubbish");

    assertThat(bad)
        .allSatisfy(token -> refused(get("/probe/anybody", token), 401, "unauthenticated"));
    refused(get("/probe/anybody", null), 401, "unauthenticated");
    refused(get("/no/such/path", null), 401, "unauthenticated");
    sees(
        get(
            "/probe/anybody",
            PEOPLE.token(Map.of("tenant_id", VELDMARK.toString(), "exp", now - 5))),
        VELDMARK);
  }

  @Test
  void strangerWithInventedKeyNamesNeitherGetsInNorKeepsOthersOut() {
    String good = PEOPLE.staff(VELDMARK, "noc_operator");
    sees(get("/probe/anybody", good), VELDMARK);

    int before = PEOPLE.keyRequests();
    IntStream.range(0, 20)
        .mapToObj(number -> PEOPLE.withInventedKey(Map.of("tenant_id", VELDMARK.toString())))
        .forEach(token -> refused(get("/probe/anybody", token), 401, "unauthenticated"));

    assertThat(PEOPLE.keyRequests() - before).isLessThanOrEqualTo(2);
    sees(get("/probe/anybody", good), VELDMARK);
  }

  @Test
  void tenantMustBeKnownAndActive() {
    refused(
        get("/probe/anybody", PEOPLE.staff(UUID.randomUUID(), "noc_operator")),
        403,
        "tenant-unknown");
    refused(
        get("/probe/anybody", PEOPLE.token(Map.of("tenant_id", "veldmark"))),
        403,
        "tenant-unknown");
    suspend(true);
    refused(get("/probe/anybody", PEOPLE.staff(OSTREL, "noc_operator")), 403, "tenant-suspended");
    sees(get("/probe/anybody", PEOPLE.staff(VELDMARK, "noc_operator")), VELDMARK);
  }

  @ParameterizedTest
  @CsvSource({
    "POST, /probe/acknowledge, noc_operator, 200",
    "POST, /probe/acknowledge, auditor, 403",
    "POST, /probe/acknowledge, no_such_role, 403",
    "GET, /probe/every-ticket, noc_supervisor, 200",
    "GET, /probe/every-ticket, noc_operator, 403",
    "GET, /probe/own-ticket, noc_operator, 200",
    "GET, /probe/own-ticket, noc_supervisor, 200",
    "GET, /probe/own-ticket, auditor, 403",
    "GET, /probe/platform, auditor, 403",
    "GET, /probe/platform, platform_admin, 403"
  })
  void roleOpensWhatItsPermissionSays(String method, String path, String role, int status) {
    call(HttpMethod.valueOf(method), path, "{\"number\":1}", PEOPLE.staff(VELDMARK, role))
        .expectStatus()
        .isEqualTo(status);
  }

  @Test
  void refusedChangeLeavesAnEntryAndARefusedReadDoesNot() {
    String person = "person-" + UUID.randomUUID();
    String token =
        PEOPLE.token(
            Map.of(
                "tenant_id",
                VELDMARK.toString(),
                "roles",
                List.of("auditor"),
                "preferred_username",
                person));
    refused(get("/probe/every-ticket", token), 403, "permission-denied");
    refused(
        call(HttpMethod.POST, "/probe/acknowledge", "{\"number\":1}", token),
        403,
        "permission-denied");

    List<String> entries =
        TenantContext.call(
            VELDMARK,
            () ->
                transaction.execute(
                    begun ->
                        database
                            .sql("select object_id from audit_event where actor_name = ?")
                            .param(person)
                            .query(String.class)
                            .list()));
    assertThat(entries).containsExactly("alarm:ack");
  }

  @Test
  void platformAdministratorReachesPlatformEndpointsOnly() {
    sees(get("/probe/platform", PEOPLE.withoutTenant("platform_admin")), Tenant.PLATFORM);
    refused(
        get("/probe/anybody", PEOPLE.withoutTenant("platform_admin")), 403, "permission-denied");
    refused(get("/probe/platform", PEOPLE.withoutTenant("auditor")), 403, "permission-denied");
    sees(get("/probe/platform-page", PEOPLE.withoutTenant("platform_admin")), Tenant.PLATFORM);
    refused(
        get("/probe/platform-page", PEOPLE.withoutTenant("noc_operator")),
        403,
        "permission-denied");
  }

  @Test
  void refusalNamesThePermissionAndComesBeforeTheBodyIsRead() {
    refused(
            call(
                HttpMethod.POST,
                "/probe/acknowledge",
                "{broken",
                PEOPLE.staff(VELDMARK, "auditor")),
            403,
            "permission-denied")
        .jsonPath("$.permission")
        .isEqualTo("alarm:ack")
        .jsonPath("$.detail")
        .isEqualTo("You do not have the permission alarm:ack. Ask your administrator.");
  }

  @Test
  void endpointOfAnotherKindIsRefusedUntilItIsGuarded() {
    refused(get("/probe/route", PEOPLE.staff(VELDMARK, "tenant_admin")), 403, "permission-denied");
  }

  @Test
  void secondRoleNeverTakesAPermissionAway() {
    call(
            HttpMethod.GET,
            "/probe/audit",
            "",
            PEOPLE.staff(VELDMARK, "tenant_admin", "platform_admin"))
        .expectStatus()
        .isOk();
  }

  @Test
  void writeWithoutATokenIsRefusedAndLeavesNothingBehind() {
    refused(
        client
            .post()
            .uri("/probe/acknowledge")
            .contentType(MediaType.APPLICATION_JSON)
            .body("{\"number\":1}")
            .exchange()
            .expectCookie()
            .doesNotExist("JSESSIONID"),
        401,
        "unauthenticated");
  }

  @Test
  void rolesOfAnUnexpectedShapeOpenNothing() {
    for (Object roles : new Object[] {"noc_operator", Map.of("noc_operator", true), List.of(1)}) {
      refused(
          call(
              HttpMethod.POST,
              "/probe/acknowledge",
              "{\"number\":1}",
              PEOPLE.token(Map.of("tenant_id", VELDMARK.toString(), "roles", roles))),
          403,
          "permission-denied");
    }
  }

  @Test
  void databaseThatDoesNotAnswerIsAProblemAndNotAWayIn() {
    LocalService.POSTGRES.pause();

    refused(
        get("/probe/anybody", PEOPLE.staff(VELDMARK, "noc_operator")), 503, "database-unavailable");
  }

  @Test
  void tenantThatCannotBeLookedUpIsAFaultAndNotAWayIn() {
    asOwner("revoke select on tenant_ref from fault_app");
    try {
      get("/probe/anybody", PEOPLE.staff(VELDMARK, "noc_operator")).expectStatus().isEqualTo(500);
    } finally {
      asOwner("grant select on tenant_ref to fault_app");
    }
  }

  private void asOwner(String statement) {
    try (var connection = DriverManager.getConnection(url, "fault_owner", ownerPassword);
        var work = connection.createStatement()) {
      work.execute(statement);
    } catch (SQLException refused) {
      throw new IllegalStateException(refused);
    }
  }

  private void suspend(boolean suspended) {
    database
        .sql("update tenant_ref set status = ? where tenant_id = ?")
        .param(suspended ? "SUSPENDED" : "ACTIVE")
        .param(OSTREL)
        .update();
  }

  private ResponseSpec get(String path, @Nullable String token) {
    return client
        .get()
        .uri(path)
        .headers(
            headers -> {
              if (token != null) {
                headers.setBearerAuth(token);
              }
            })
        .exchange();
  }

  private ResponseSpec call(HttpMethod method, String path, String body, String token) {
    return client
        .method(method)
        .uri(path)
        .headers(headers -> headers.setBearerAuth(token))
        .contentType(MediaType.APPLICATION_JSON)
        .body(body)
        .exchange();
  }

  private static void sees(ResponseSpec answer, @Nullable UUID tenant) {
    answer
        .expectStatus()
        .isOk()
        .expectBody(ProbeController.Seen.class)
        .isEqualTo(new ProbeController.Seen(tenant));
  }

  private static RestTestClient.BodyContentSpec refused(
      ResponseSpec answer, int status, String code) {
    return answer
        .expectStatus()
        .isEqualTo(status)
        .expectHeader()
        .contentType(MediaType.APPLICATION_PROBLEM_JSON)
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo(code);
  }
}
