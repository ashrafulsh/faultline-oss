package dev.faultline.intake.adapter.in.ves;

import com.networknt.schema.Error;
import com.networknt.schema.InputFormat;
import com.networknt.schema.Schema;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import dev.faultline.intake.domain.VesEvent;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadConstraints;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Component
class VesDocuments {

  private static final int LONGEST_ID = 1024;
  static final int MOST_EVENTS = 100;
  static final int MOST_EVENT_BYTES = 900 * 1024;

  private static final int DEEPEST = 20;
  private static final int LONGEST_TEXT = 300;
  private static final long LAST_MICROSECOND = 253_402_300_799_999_999L;
  private static final TypeReference<Map<String, Object>> CONTENT = new TypeReference<>() {};

  static final class Refused extends Exception {

    private static final long serialVersionUID = 1L;

    private final int code;

    Refused(int code, String text) {
      super(text.length() > LONGEST_TEXT ? text.substring(0, LONGEST_TEXT) : text);
      this.code = code;
    }

    int code() {
      return code;
    }

    String text() {
      return getMessage();
    }
  }

  private final JsonMapper json =
      JsonMapper.builder(
              JsonFactory.builder()
                  .streamReadConstraints(
                      StreamReadConstraints.builder().maxNestingDepth(DEEPEST).build())
                  .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
                  .build())
          .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
          .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
          .build();
  private final Schema schema;

  VesDocuments() {
    try (InputStream file =
        new ClassPathResource("CommonEventFormat_30.2.1_ONAP.json").getInputStream()) {
      schema =
          SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_4)
              .getSchema(file, InputFormat.JSON);
    } catch (IOException missing) {
      throw new UncheckedIOException(missing);
    }
  }

  List<VesEvent> read(byte[] body, boolean isBatch) throws Refused {
    JsonNode document = parsed(body);
    String wanted = isBatch ? "eventList" : "event";
    if (document.size() != 1 || !document.has(wanted)) {
      throw new Refused(400, "The body must be an object with the one field " + wanted + ".");
    }
    if (isBatch && (document.get(wanted).isEmpty() || document.get(wanted).size() > MOST_EVENTS)) {
      throw new Refused(400, "A batch has 1 to " + MOST_EVENTS + " events.");
    }
    List<Error> faults =
        schema.validate(
            document, context -> context.executionConfig(config -> config.failFast(true)));
    if (!faults.isEmpty()) {
      Error first = faults.getFirst();
      throw new Refused(400, first.getInstanceLocation() + ": " + first.getMessage());
    }
    List<VesEvent> events = new ArrayList<>();
    for (JsonNode one : isBatch ? document.get(wanted) : List.of(document.get(wanted))) {
      events.add(event(one));
    }
    if (body.length > MOST_EVENT_BYTES / 2
        && events.stream().anyMatch(event -> sizeOf(event) > MOST_EVENT_BYTES)) {
      throw new Refused(413, "One event may have " + MOST_EVENT_BYTES / 1024 + " KiB at most.");
    }
    return events;
  }

  private VesEvent event(JsonNode event) throws Refused {
    JsonNode header = event.get("commonEventHeader");
    if (header.get("eventId").asString().length() > LONGEST_ID) {
      throw new Refused(400, "eventId may have " + LONGEST_ID + " characters at most.");
    }
    long micros = whole(header, "lastEpochMicrosec");
    if (micros > LAST_MICROSECOND) {
      throw new Refused(400, "lastEpochMicrosec must lie before the year 10000.");
    }
    return new VesEvent(
        header.get("eventId").asString(),
        whole(header, "sequence"),
        Instant.EPOCH.plus(micros, ChronoUnit.MICROS),
        json.convertValue(event, CONTENT));
  }

  private static long whole(JsonNode header, String field) throws Refused {
    JsonNode number = header.get(field);
    if (!number.canConvertToLong() || !number.canConvertToExactIntegral() || number.asLong() < 0) {
      throw new Refused(400, field + " must be a whole number that is not negative.");
    }
    return number.asLong();
  }

  private int sizeOf(VesEvent event) {
    return json.writeValueAsBytes(event.content()).length;
  }

  private JsonNode parsed(byte[] body) throws Refused {
    try {
      return json.readTree(body);
    } catch (JacksonException unreadable) {
      throw new Refused(400, "The body is not good JSON: " + unreadable.getOriginalMessage());
    }
  }
}
