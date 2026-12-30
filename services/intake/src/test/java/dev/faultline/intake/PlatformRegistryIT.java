package dev.faultline.intake;

import static org.assertj.core.api.Assertions.assertThat;

import dev.faultline.intake.Calls.Answer;
import dev.faultline.platformtest.TestIdentity;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.IntStream;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;

class PlatformRegistryIT extends RegistryTest {

  @Autowired
  @Qualifier("platformDatabase")
  private DataSource platformLogin;

  @Autowired
  @Qualifier("platformTransactions")
  private PlatformTransactionManager platformTransactions;

  @Test
  void f08T14_rangesOfTwoOperatorsCannotOverlap() {
    UUID veldmark = operator(false);
    UUID ostrel = operator(false);
    String block = block();

    Answer set = setRanges(veldmark, List.of(block + "128/25", block + "0/26"));

    assertThat(set.status()).as(set.body().toString()).isEqualTo(200);
    assertThat(set.body().get("ranges").valueStream().map(JsonNode::asString))
        .containsExactly(block + "0/26", block + "128/25");
    refused(setRanges(ostrel, List.of(block + "0/24")), 409, "range-taken");
    refused(setRanges(ostrel, List.of(block + "200/32")), 409, "range-taken");
    assertThat(platform().get(Calls.RANGES + "/" + ostrel).body().get("ranges")).isEmpty();
    assertThat(setRanges(ostrel, List.of(block + "64/26")).status()).isEqualTo(200);
    assertThat(setRanges(veldmark, List.of()).status()).isEqualTo(200);
    assertThat(setRanges(ostrel, List.of(block + "0/24")).status()).isEqualTo(200);
  }

  @Test
  void rangesAreChangedOnTheStateThatWasSeenAndEachChangeIsAnEntryOfTheOperator() {
    UUID tenant = operator(false);
    String path = Calls.RANGES + "/" + tenant;
    String block = block();
    Map<String, Object> wanted = Map.of("ranges", List.of(block + "0/24"));

    Answer empty = platform().get(path);
    Answer set = platform().put(path, empty.tag(), wanted);

    refused(platform().put(path, empty.tag(), wanted), 412, "changed-meanwhile");
    refused(platform().put(path, null, wanted), 428, "if-match-missing");
    assertThat(platform().get(path).tag()).isEqualTo(set.tag()).isNotEqualTo(empty.tag());
    assertThat(platform().put(path, set.tag(), wanted).tag()).isEqualTo(set.tag());
    JsonNode entries =
        admin(tenant).get("/api/intake/v1/audit-events?objectId=" + tenant).body().get("items");
    assertThat(entries.findValuesAsString("action")).containsExactly("tenant.address-ranges-set");
    assertThat(entries.get(0).get("after").toString()).contains(block + "0/24");
  }

  @Test
  void rangesThatAreNoneAreNamed() {
    UUID tenant = operator(false);

    refused(
        setRanges(tenant, List.of("10.1.2.0/24", "10.1.2.128/25", "nothing")),
        "validation",
        "/ranges/1");
    refused(setRanges(tenant, List.of("10.1.2.1/24")), "validation", "/ranges/0");
    refused(
        setRanges(tenant, IntStream.range(0, 65).mapToObj("10.3.%d.0/24"::formatted).toList()),
        "validation",
        "/ranges");
    refused(platform().get(Calls.RANGES + "/" + UUID.randomUUID()), 404, "tenant-not-found");
  }

  @Test
  void platformFindsTheOwnerOfAnEngineAndTakesItAwayWithAReason() {
    UUID tenant = operator(false);
    Calls admin = admin(tenant);
    String profile = admin.made(Calls.PROFILES, profile("Core routers")).get("id").asString();
    String engine = engine();
    String source =
        admin.made(Calls.SOURCES, trap("NR-AGG-03", profile, engine)).get("id").asString();
    String path = Calls.OWNERS + "/" + engine;
    String find = Calls.OWNERS + "?engineId=" + engine;

    Answer owner = platform().get(find);

    assertThat(owner.status()).as(owner.body().toString()).isEqualTo(200);
    assertThat(owner.body().get("tenantId").asString()).isEqualTo(tenant.toString());
    assertThat(owner.body().get("sourceId").asString()).isEqualTo(source);
    refused(admin.get(find), 403, "permission-denied");
    refused(platform().delete(path + "?reason=Moved house", "\"1\""), 412, "changed-meanwhile");
    assertThat(platform().delete(path + "?reason=no", owner.tag()).status()).isEqualTo(400);
    assertThat(platform().delete(path, owner.tag()).status()).isEqualTo(400);

    assertThat(platform().delete(path + "?reason=Moved house", owner.tag()).status())
        .isEqualTo(204);

    refused(platform().get(find), 404, "engine-not-found");
    Answer left = admin.get(Calls.SOURCES + "/" + source);
    assertThat(left.tag()).isEqualTo("\"2\"");
    assertThat(left.body().path("engineId").asString("")).isEmpty();
    JsonNode entry =
        admin.get("/api/intake/v1/audit-events?objectId=" + source).body().get("items").get(0);
    assertThat(entry.get("action").asString()).isEqualTo("engine-owner.removed");
    assertThat(entry.get("reason").asString()).isEqualTo("Moved house");
    UUID other = operator(false);
    String theirs = admin(other).made(Calls.PROFILES, profile("Core routers")).get("id").asString();
    assertThat(admin(other).post(Calls.SOURCES, trap("OS-AGG-01", theirs, engine)).status())
        .isEqualTo(201);
  }

  @Test
  void loginOfThePlatformReachesTheOwnersTheQuarantineTheCountsAndNothingElse() {
    JdbcClient platform = JdbcClient.create(platformLogin);
    TransactionTemplate transactions = new TransactionTemplate(platformTransactions);

    List<String> rights =
        transactions.execute(
            begun ->
                platform
                    .sql(
                        """
                        select table_name || ' ' || privilege_type
                          from information_schema.role_table_grants
                         where grantee = current_user
                         order by 1
                        """)
                    .query(String.class)
                    .list());

    assertThat(rights)
        .containsExactly(
            "engine_owner SELECT",
            "intake_account_minute DELETE",
            "intake_account_minute INSERT",
            "intake_account_minute SELECT",
            "intake_account_minute UPDATE",
            "intake_run DELETE",
            "intake_run INSERT",
            "intake_run SELECT",
            "intake_run UPDATE",
            "loss_record DELETE",
            "loss_record INSERT",
            "loss_record SELECT",
            "loss_record UPDATE",
            "quarantined_event DELETE",
            "quarantined_event SELECT",
            "source_status INSERT",
            "source_status SELECT",
            "source_status UPDATE",
            "spool_position INSERT",
            "spool_position SELECT",
            "spool_position UPDATE",
            "tenant_ref SELECT");
  }

  @Test
  void engineerManagesSourcesAndNoCredentials() {
    Calls engineer =
        new Calls(client, TestIdentity.shared().staff(operator(false), "network_engineer"));

    assertThat(engineer.get(Calls.SOURCES).status()).isEqualTo(200);
    refused(engineer.get(Calls.PROFILES), 403, "permission-denied");
  }
}
