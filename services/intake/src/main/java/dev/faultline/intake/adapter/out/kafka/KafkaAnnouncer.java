package dev.faultline.intake.adapter.out.kafka;

import dev.faultline.intake.application.Announcer;
import dev.faultline.intake.domain.SourceEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import org.springframework.kafka.KafkaException;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;

@Component
class KafkaAnnouncer implements Announcer {

  private record Sent(SourceEvent event, CompletableFuture<Boolean> isStored) {}

  private final KafkaTemplate<String, String> kafka;
  private final EventRecords records;

  KafkaAnnouncer(KafkaTemplate<String, String> kafka, EventRecords records) {
    this.kafka = kafka;
    this.records = records;
  }

  @Override
  public List<SourceEvent> announce(List<SourceEvent> events) {
    List<Sent> sent = new ArrayList<>();
    for (SourceEvent event : events) {
      Sent one = send(event);
      if (!one.isStored().getNow(true)) {
        break;
      }
      sent.add(one);
    }
    kafka.flush();
    return sent.stream().filter(one -> one.isStored().join()).map(Sent::event).toList();
  }

  private Sent send(SourceEvent event) {
    try {
      return new Sent(
          event, kafka.send(records.ofNew(event)).handle((stored, failure) -> failure == null));
    } catch (KafkaException away) {
      return new Sent(event, CompletableFuture.completedFuture(false));
    }
  }
}
