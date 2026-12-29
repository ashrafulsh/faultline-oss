package dev.faultline.intake.adapter.out.kafka;

import static org.assertj.core.api.Assertions.assertThat;

import dev.faultline.intake.domain.SourceEvent;
import dev.faultline.platform.telemetry.Traces;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import tools.jackson.databind.json.JsonMapper;

class KafkaAnnouncerTest {

  private final FakeKafka kafka = new FakeKafka();
  private final KafkaAnnouncer announcer =
      new KafkaAnnouncer(
          kafka.template, new EventRecords(JsonMapper.shared(), Mockito.mock(Traces.class)));

  @Test
  void saysWhichEventsAreStoredAndStopsAtTheFirstRefusal() {
    List<SourceEvent> events =
        List.of(
            KafkaEventPublisherTest.numbered(1),
            KafkaEventPublisherTest.numbered(2),
            KafkaEventPublisherTest.numbered(3));
    kafka.storesOnly(value -> !value.contains("\"ticks\":2}"));

    assertThat(announcer.announce(events)).containsExactly(events.getFirst());
    assertThat(kafka.stored()).hasSize(1);
  }
}
