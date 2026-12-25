package dev.faultline.brokers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class RabbitDefinitionsTest {

  private static final Map<String, String> PASSWORDS =
      Map.of("intake", "one", "fault", "two", "opsdesk", "three", "operator", "four");
  private static final String TEXT = RabbitDefinitions.of(QueueList.ofTheProduct(), PASSWORDS);
  private static final JsonNode DEFINITIONS = JsonMapper.shared().readTree(TEXT);

  @Test
  void queuesOfThePlanAndTheirDeadLetters() {
    assertThat(DEFINITIONS.get("queues").findValuesAsString("name"))
        .containsExactly(
            "intake.discovery-job",
            "intake.discovery-job.dlq",
            "intake.resync-job",
            "intake.resync-job.dlq",
            "opsdesk.notify-email",
            "opsdesk.notify-email.dlq",
            "opsdesk.notify-webhook",
            "opsdesk.notify-webhook.dlq",
            "hub.delivery",
            "hub.delivery.dlq",
            "opsdesk.reindex-job",
            "opsdesk.reindex-job.dlq",
            "inventory.import-job",
            "inventory.import-job.dlq");
  }

  @Test
  void queueLosesNothingOnTheWayToItsDeadLetters() {
    assertThat(DEFINITIONS.get("queues").get(0).get("arguments").toString())
        .isEqualTo(
            """
            {"x-dead-letter-exchange":"dead",\
            "x-dead-letter-routing-key":"intake.discovery-job.dlq",\
            "x-dead-letter-strategy":"at-least-once",\
            "x-delayed-retry-max":300000,"x-delayed-retry-min":5000,\
            "x-delayed-retry-type":"failed","x-delivery-limit":8,\
            "x-overflow":"reject-publish","x-queue-type":"quorum"}""");
  }

  @Test
  void serviceMayOnlyUseItsOwnQueues() {
    assertThat(DEFINITIONS.get("permissions").valueStream().map(JsonNode::toString))
        .containsExactly(
            rights("fault", "^(intake\\\\.resync-job|hub\\\\.delivery)$", "^$"),
            rights("intake", "^$", "^(intake\\\\.discovery-job|intake\\\\.resync-job)$"),
            rights("operator", "^$", "^$"),
            rights(
                "opsdesk",
                "^(opsdesk\\\\.notify-email|opsdesk\\\\.notify-webhook|hub\\\\.delivery"
                    + "|opsdesk\\\\.reindex-job)$",
                "^(opsdesk\\\\.notify-email|opsdesk\\\\.notify-webhook|hub\\\\.delivery"
                    + "|opsdesk\\\\.reindex-job)$"));
  }

  @Test
  void inventoryWorksOnItsOwnImportsAndOnNothingElse() {
    String text = RabbitDefinitions.of(QueueList.ofTheProduct(), Map.of("inventory", "five"));

    assertThat(JsonMapper.shared().readTree(text).get("permissions").get(0).toString())
        .isEqualTo(
            rights(
                "inventory",
                "^(intake\\\\.discovery-job|hub\\\\.delivery|inventory\\\\.import-job)$",
                "^(inventory\\\\.import-job)$"));
  }

  @Test
  void passwordsAreHashedAndTheSameListGivesTheSameText() {
    assertThat(TEXT)
        .isEqualTo(RabbitDefinitions.of(QueueList.ofTheProduct(), PASSWORDS))
        .doesNotContain("three");
    assertThat(RabbitDefinitions.hash("intake", "one"))
        .isNotEqualTo(RabbitDefinitions.hash("fault", "one"));
  }

  @Test
  void mistakeInTheListIsRefused() {
    assertThatThrownBy(() -> new QueuePlan("Notify", List.of("fault"), "fault"))
        .hasMessageContaining("Notify");
    assertThatThrownBy(() -> new QueuePlan("hub.delivery", List.of(), "fault"))
        .hasMessageContaining("no producer");
    assertThatThrownBy(() -> new QueuePlan("hub.delivery", List.of("fault"), "a|b"))
        .hasMessageContaining("a|b");
    QueueList list = QueueList.ofTheProduct();
    assertThatThrownBy(() -> list.and(list)).hasMessageContaining("intake.discovery-job");
  }

  private static String rights(String user, String write, String read) {
    return "{\"configure\":\"^$\",\"read\":\"%s\",\"user\":\"%s\",\"vhost\":\"faultline\",\"write\":\"%s\"}"
        .formatted(read, user, write);
  }
}
