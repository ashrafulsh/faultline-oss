package dev.faultline.fault.adapter.in.kafka;

import dev.faultline.fault.application.SliceEvents;
import dev.faultline.fault.domain.SliceEvent;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

@Component
class RawEventListener {

  private static final Logger LOG = LoggerFactory.getLogger(RawEventListener.class);

  private final SliceEvents events;
  private final JsonMapper json;

  RawEventListener(SliceEvents events, JsonMapper json) {
    this.events = events;
    this.json = json;
  }

  record Message(UUID messageId, UUID tenantId, Instant receivedAt, String rawText) {

    boolean isComplete() {
      return messageId != null && tenantId != null && receivedAt != null && rawText != null;
    }
  }

  @KafkaListener(topics = "intake.raw-event.v1", groupId = "fault-normaliser", batch = "true")
  void receive(List<ConsumerRecord<String, String>> poll) {
    List<SliceEvent> readable = poll.stream().map(this::read).flatMap(Optional::stream).toList();
    try {
      events.add(readable);
    } catch (DataIntegrityViolationException refused) {
      readable.forEach(this::addUnlessRefused);
    }
  }

  private void addUnlessRefused(SliceEvent event) {
    try {
      events.add(List.of(event));
    } catch (DataIntegrityViolationException refused) {
      LOG.warn("skipped record {} because the database refuses it", event.id());
    }
  }

  private Optional<SliceEvent> read(ConsumerRecord<String, String> stored) {
    if (stored.value() == null) {
      LOG.warn("skipped an empty record at {}", place(stored));
      return Optional.empty();
    }
    try {
      Message message = json.readValue(stored.value(), Message.class);
      if (message != null && message.isComplete()) {
        return Optional.of(
            new SliceEvent(
                message.messageId(), message.tenantId(), message.receivedAt(), message.rawText()));
      }
      LOG.warn("skipped an incomplete record at {}", place(stored));
    } catch (JacksonException unreadable) {
      LOG.warn("skipped an unreadable record at {}", place(stored));
    }
    return Optional.empty();
  }

  private static String place(ConsumerRecord<String, String> stored) {
    return stored.topic() + "-" + stored.partition() + "@" + stored.offset();
  }
}
