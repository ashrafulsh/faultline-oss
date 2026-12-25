package dev.faultline.inventory;

import static dev.faultline.platformtest.TestIdentity.OSTREL;
import static dev.faultline.platformtest.TestIdentity.VELDMARK;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import dev.faultline.inventory.Calls.Answer;
import dev.faultline.platformtest.TestIdentity;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureRestTestClient;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.web.servlet.client.RestTestClient;
import tools.jackson.databind.JsonNode;

@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@AutoConfigureRestTestClient
@ContextConfiguration(initializers = InventoryServices.class)
class TenantSettingsIT {

  private final Calls veldmark;
  private final Calls ostrel;

  @Autowired private JdbcClient database;

  @Autowired
  TenantSettingsIT(RestTestClient client) {
    veldmark = administrator(client, VELDMARK);
    ostrel = administrator(client, OSTREL);
  }

  private static Calls administrator(RestTestClient client, UUID tenant) {
    return new Calls(client, TestIdentity.shared().staff(tenant, "tenant_admin"));
  }

  @Test
  void f03T15_newValueReachesTheServicesAndNoOtherTenant() {
    Answer before = veldmark.get(Calls.SETTINGS);
    int others = value(ostrel.get(Calls.SETTINGS), "autoTicketAfterSeconds").asInt();
    int wanted = value(before, "autoTicketAfterSeconds").asInt() % 3_600 + 60;

    Answer after = veldmark.settings(before.tag(), Map.of("autoTicketAfterSeconds", wanted));

    assertThat(after.status()).as(after.body().toString()).isEqualTo(200);
    assertThat(after.tag()).isNotEqualTo(before.tag());
    assertThat(value(after, "autoTicketAfterSeconds").asInt()).isEqualTo(wanted);
    assertThat(value(after, "autoTicket").asBoolean()).isTrue();
    assertThat(veldmark.get(Calls.SETTINGS)).isEqualTo(after);
    JsonNode entry =
        veldmark
            .get("/api/inventory/v1/audit-events?limit=1&action=tenant.settings-changed")
            .body()
            .get("items")
            .get(0);
    assertThat(entry.get("before").get("autoTicketAfterSeconds").asInt())
        .isEqualTo(value(before, "autoTicketAfterSeconds").asInt());
    assertThat(entry.get("after").get("autoTicketAfterSeconds").asInt()).isEqualTo(wanted);
    assertThat(entry.get("after").get("autoTicket").asBoolean()).isTrue();
    await()
        .atMost(Duration.ofSeconds(2))
        .until(
            () ->
                database
                    .sql(
                        """
                        select settings ->> 'autoTicketAfterSeconds' from tenant_ref
                         where slug = 'veldmark'
                        """)
                    .query(String.class)
                    .optional()
                    .filter(String.valueOf(wanted)::equals)
                    .isPresent());
    assertThat(value(ostrel.get(Calls.SETTINGS), "autoTicketAfterSeconds").asInt())
        .isEqualTo(others);
  }

  @Test
  void f03T15_unknownKeysAndValuesOutsideTheLimitsAreNamedAndChangeNothing() {
    Answer before = ostrel.get(Calls.SETTINGS);
    Map<String, Object> wrong = new LinkedHashMap<>();
    wrong.put("autoTicket", "yes");
    wrong.put("autoTicketAfterSeconds", 59);
    wrong.put("pagingHoldSeconds", 61);
    wrong.put("pagingHoldEmergencySeconds", 1.5);
    wrong.put("a/b~c", true);
    wrong.put("allowLegacySnmp", null);

    Answer refused = ostrel.settings(before.tag(), wrong);

    assertThat(refused.status()).isEqualTo(422);
    assertThat(refused.code()).isEqualTo("settings-refused");
    assertThat(refused.body().get("errors").findValuesAsString("pointer"))
        .containsExactly(
            "/settings/autoTicket",
            "/settings/autoTicketAfterSeconds",
            "/settings/pagingHoldSeconds",
            "/settings/pagingHoldEmergencySeconds",
            "/settings/a~1b~0c",
            "/settings/allowLegacySnmp");
    assertThat(ostrel.get(Calls.SETTINGS)).isEqualTo(before);
  }

  @Test
  void f03T15_theBodyCannotNameAnotherTenant() {
    Answer before = veldmark.get(Calls.SETTINGS);

    Answer answer =
        ostrel.call(
            HttpMethod.PUT,
            Calls.SETTINGS + "?tenantId=" + VELDMARK,
            Map.of("tenantId", VELDMARK, "settings", Map.of("pagingHoldSeconds", 44)),
            Map.of("If-Match", String.valueOf(ostrel.get(Calls.SETTINGS).tag())));

    assertThat(answer.status()).isEqualTo(200);
    assertThat(veldmark.get(Calls.SETTINGS)).isEqualTo(before);
    assertThat(value(ostrel.get(Calls.SETTINGS), "pagingHoldSeconds").asInt()).isEqualTo(44);
  }

  @Test
  void f03T08_changeNeedsTheStateItSaw() {
    assertThat(veldmark.settings(null, Map.of()).status()).isEqualTo(428);
    assertThat(veldmark.settings("\"0\"", Map.of()).status()).isEqualTo(412);
  }

  @Test
  void settingThatIsLeftOutGetsItsDefault() {
    ostrel.settings(ostrel.get(Calls.SETTINGS).tag(), Map.of("autoTicket", false));
    Answer after =
        ostrel.settings(ostrel.get(Calls.SETTINGS).tag(), Map.of("pagingHoldSeconds", 15));

    assertThat(
            database
                .sql("select settings::text from tenant_ref where slug = 'ostrel'")
                .query(String.class)
                .single())
        .isEqualTo("{}");

    assertThat(value(after, "autoTicket").asBoolean()).isTrue();
    assertThat(
            ostrel
                .call(
                    HttpMethod.PUT,
                    Calls.SETTINGS,
                    Map.of(),
                    Map.of("If-Match", String.valueOf(after.tag())))
                .status())
        .isEqualTo(400);
  }

  private static JsonNode value(Answer answer, String key) {
    return answer
        .body()
        .get("items")
        .valueStream()
        .filter(setting -> setting.get("key").asString().equals(key))
        .findFirst()
        .orElseThrow()
        .get("value");
  }
}
