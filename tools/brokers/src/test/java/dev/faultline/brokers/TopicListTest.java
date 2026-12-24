package dev.faultline.brokers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class TopicListTest {

  @Test
  void listOfTheProductIsRead() {
    TopicList list = TopicList.ofTheProduct();

    assertThat(list.topics()).hasSize(14);
    assertThat(list.topics().getFirst())
        .isEqualTo(
            new TopicPlan(
                "intake.raw-event.v1",
                "intake",
                12,
                3,
                Map.of("fault", List.of("fault-normaliser"))));
  }

  @ParameterizedTest
  @CsvSource({
    "raw-event, intake, 1, 3, fault, fault-normaliser",
    "intake.raw-event.v1, fault, 1, 3, fault, fault-normaliser",
    "intake.raw-event.v1, intake, 0, 3, fault, fault-normaliser",
    "intake.raw-event.v1, intake, 1, 8, fault, fault-normaliser",
    "intake.raw-event.v1, intake, 1, 3, fault, intake-normaliser",
    "intake.raw-event.v1, intake, 1, 3, fault, *",
    "intake.raw-event.v1, intake, 1, 3, fault, fault-*-x"
  })
  void mistakeIsRefused(
      String name, String owner, int partitions, int days, String service, String group) {
    Map<String, List<String>> readers = Map.of(service, List.of(group));

    assertThatThrownBy(() -> new TopicPlan(name, owner, partitions, days, readers))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void sameTopicTwiceIsRefused() {
    TopicList list = TopicList.ofTheProduct();

    assertThatThrownBy(() -> list.and(list)).hasMessageContaining("intake.raw-event.v1");
  }

  @Test
  void unknownWordIsRefused() {
    byte[] yaml =
        "topics: [{name: a.b.v1, owner: a, partitions: 1, reader: {}}]"
            .getBytes(StandardCharsets.UTF_8);

    assertThatThrownBy(() -> TopicList.read(new ByteArrayInputStream(yaml)))
        .hasMessageContaining("reader");
  }
}
