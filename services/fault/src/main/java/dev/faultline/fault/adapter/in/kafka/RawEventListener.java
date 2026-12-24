package dev.faultline.fault.adapter.in.kafka;

import dev.faultline.fault.application.SliceEvents;
import dev.faultline.fault.domain.SliceEvent;
import dev.faultline.platform.messaging.EventConsumer;
import dev.faultline.platform.messaging.Message;
import dev.faultline.platform.messaging.MessageRefused;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;

@Component
class RawEventListener implements EventConsumer {

  private static final Instant LATEST = Instant.parse("9999-12-31T23:59:59Z");
  private static final int LONGEST_TEXT = 8_192;

  private final SliceEvents events;

  RawEventListener(SliceEvents events) {
    this.events = events;
  }

  record RawEvent(
      @Nullable UUID messageId, @Nullable Instant receivedAt, @Nullable String rawText) {

    boolean isStorable() {
      return messageId != null
          && receivedAt != null
          && !receivedAt.isAfter(LATEST)
          && rawText != null
          && !rawText.isEmpty()
          && rawText.codePointCount(0, rawText.length()) <= LONGEST_TEXT
          && rawText.indexOf(0) < 0;
    }
  }

  @Override
  public String group() {
    return "fault-normaliser";
  }

  @Override
  public String topic() {
    return "intake.raw-event.v1";
  }

  @Override
  public void handle(List<Message> messages) {
    List<SliceEvent> lines = new ArrayList<>(messages.size());
    for (Message message : messages) {
      RawEvent event = message.as(RawEvent.class);
      if (!event.isStorable()) {
        throw new MessageRefused("not-storable", null);
      }
      lines.add(
          new SliceEvent(message.id(), message.tenantId(), event.receivedAt(), event.rawText()));
    }
    events.add(lines);
  }
}
