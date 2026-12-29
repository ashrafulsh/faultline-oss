package dev.faultline.intake.adapter.out.kafka;

import com.fasterxml.jackson.annotation.JsonInclude;
import dev.faultline.intake.domain.SourceEvent;
import dev.faultline.intake.domain.SourceSeq;
import dev.faultline.platform.messaging.Headers;
import dev.faultline.platform.telemetry.Traces;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

@Component
class EventRecords {

  static final String TOPIC = "intake.raw-event.v4";

  private interface LeftOutWhenEmpty {
    @JsonInclude(JsonInclude.Include.NON_NULL)
    Long sequence();

    @JsonInclude(JsonInclude.Include.NON_NULL)
    String eventId();
  }

  private final JsonMapper json;
  private final Traces traces;

  EventRecords(JsonMapper json, Traces traces) {
    this.json = json.rebuild().addMixIn(SourceSeq.class, LeftOutWhenEmpty.class).build();
    this.traces = traces;
  }

  ProducerRecord<String, String> ofNew(SourceEvent event) {
    ProducerRecord<String, String> record = of(event, json.writeValueAsString(event));
    String trace = traces.ofRawEvent(TOPIC);
    if (trace != null) {
      record.headers().add(Traces.HEADER, trace.getBytes(StandardCharsets.US_ASCII));
    }
    return record;
  }

  SourceEvent read(byte[] content) {
    return json.readValue(content, SourceEvent.class);
  }

  ProducerRecord<String, String> of(SourceEvent event, String content) {
    ProducerRecord<String, String> record =
        new ProducerRecord<>(TOPIC, event.tenantId() + ":" + event.sourceId(), content);
    Headers.write(
        record,
        event.messageId(),
        event.tenantId(),
        "raw-event",
        Map.of(Headers.SCHEMA_VERSION, "4", Headers.OCCURRED_AT, event.receivedAt().toString()));
    return record;
  }
}
