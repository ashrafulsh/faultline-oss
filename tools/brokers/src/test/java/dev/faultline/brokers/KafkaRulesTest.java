package dev.faultline.brokers;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class KafkaRulesTest {

  @Test
  void ownerWritesAndReadersReadAndNobodyElseDoesAnything() {
    TopicPlan topic =
        new TopicPlan(
            "fault.alarm-changed.v1",
            "fault",
            6,
            7,
            Map.of("fault", List.of("fault-live-*"), "opsdesk", List.of("opsdesk-tickets")));

    assertThat(KafkaRules.of(new TopicList(List.of(topic))))
        .extracting(
            rule ->
                "%s %s %s %s %s"
                    .formatted(
                        rule.entry().principal(),
                        rule.entry().operation(),
                        rule.pattern().resourceType(),
                        rule.pattern().name(),
                        rule.pattern().patternType()))
        .containsExactlyInAnyOrder(
            "User:fault WRITE TOPIC fault.alarm-changed.v1 LITERAL",
            "User:fault WRITE TRANSACTIONAL_ID fault- PREFIXED",
            "User:fault READ TOPIC fault.alarm-changed.v1.dlt. PREFIXED",
            "User:fault DESCRIBE_CONFIGS TOPIC fault.alarm-changed.v1 LITERAL",
            "User:fault READ TOPIC fault.alarm-changed.v1 LITERAL",
            "User:fault READ GROUP fault-live- PREFIXED",
            "User:opsdesk READ TOPIC fault.alarm-changed.v1 LITERAL",
            "User:opsdesk READ GROUP opsdesk-tickets LITERAL",
            "User:opsdesk WRITE TOPIC fault.alarm-changed.v1.dlt.opsdesk-tickets LITERAL");
  }
}
