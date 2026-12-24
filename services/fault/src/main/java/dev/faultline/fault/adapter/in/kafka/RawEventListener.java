package dev.faultline.fault.adapter.in.kafka;

import dev.faultline.fault.application.SliceEvents;
import dev.faultline.fault.domain.SliceEvent;
import dev.faultline.platform.tenancy.TenantContext;
import dev.faultline.platform.tenancy.TenantDirectory;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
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
  private static final Instant LATEST = Instant.parse("9999-12-31T23:59:59Z");
  private static final int LONGEST_TEXT = 8_192;

  private final SliceEvents events;
  private final TenantDirectory tenants;
  private final JsonMapper json;

  RawEventListener(SliceEvents events, TenantDirectory tenants, JsonMapper json) {
    this.events = events;
    this.tenants = tenants;
    this.json = json;
  }

  record Message(UUID messageId, UUID tenantId, Instant receivedAt, String rawText) {

    boolean isStorable() {
      return messageId != null
          && tenantId != null
          && receivedAt != null
          && !receivedAt.isAfter(LATEST)
          && rawText != null
          && !rawText.isEmpty()
          && rawText.codePointCount(0, rawText.length()) <= LONGEST_TEXT
          && rawText.indexOf(0) < 0;
    }
  }

  @KafkaListener(topics = "intake.raw-event.v1", groupId = "fault-normaliser", batch = "true")
  void receive(List<ConsumerRecord<String, String>> poll) {
    Map<UUID, List<SliceEvent>> readable =
        poll.stream()
            .map(this::read)
            .flatMap(Optional::stream)
            .collect(Collectors.groupingBy(SliceEvent::tenantId));
    Set<UUID> known = tenants.known(readable.keySet());
    readable.forEach(
        (tenant, ofTenant) -> {
          if (known.contains(tenant)) {
            TenantContext.run(tenant, () -> add(ofTenant));
          } else {
            LOG.warn(
                "skipped {} records of the unknown tenant {}, the first is {}",
                ofTenant.size(),
                tenant,
                ofTenant.getFirst().id());
          }
        });
  }

  private void add(List<SliceEvent> ofTenant) {
    try {
      events.add(ofTenant);
    } catch (DataIntegrityViolationException refused) {
      ofTenant.forEach(this::addUnlessRefused);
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
      if (message != null && message.isStorable()) {
        return Optional.of(
            new SliceEvent(
                message.messageId(), message.tenantId(), message.receivedAt(), message.rawText()));
      }
      LOG.warn("skipped a record that cannot be stored at {}", place(stored));
    } catch (JacksonException unreadable) {
      LOG.warn("skipped an unreadable record at {}", place(stored));
    }
    return Optional.empty();
  }

  private static String place(ConsumerRecord<String, String> stored) {
    return stored.topic() + "-" + stored.partition() + "@" + stored.offset();
  }
}
