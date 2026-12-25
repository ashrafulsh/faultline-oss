package dev.faultline.platform.messaging;

import dev.faultline.platform.telemetry.Traces;
import java.nio.charset.StandardCharsets;
import java.time.DateTimeException;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.header.Header;
import org.jspecify.annotations.Nullable;

public final class Headers {

  interface Named {
    @Nullable String value(String name);
  }

  public static final String MESSAGE_ID = "message_id";
  public static final String TENANT_ID = "tenant_id";
  public static final String TYPE = "type";
  public static final String SCHEMA_VERSION = "schema_version";
  public static final String OCCURRED_AT = "occurred_at";
  static final String KEY = "msg_key";
  static final String REASON = "dlt-reason";
  static final String OFFSET = "dlt-original-offset";
  static final String EMPTIED = "dlt-value-too-large";
  static final String BAD_TENANT = "bad-tenant";

  private Headers() {}

  public static void write(
      ProducerRecord<String, String> record,
      UUID message,
      UUID tenant,
      String type,
      Map<String, String> others) {
    all(message, tenant, type, others)
        .forEach(
            (name, value) -> record.headers().add(name, value.getBytes(StandardCharsets.UTF_8)));
  }

  static Map<String, String> all(
      UUID message, UUID tenant, String type, Map<String, String> others) {
    Map<String, String> all = new LinkedHashMap<>();
    all.put(MESSAGE_ID, message.toString());
    all.put(TENANT_ID, tenant.toString());
    all.put(TYPE, type);
    all.putAll(others);
    return all;
  }

  static Message read(ConsumerRecord<String, String> record) {
    return read(name -> value(record, name), record.key(), record.value());
  }

  static Message read(Named headers, @Nullable String key, @Nullable String value) {
    UUID tenant = tenant(headers.value(TENANT_ID), key);
    if (value == null) {
      throw new MessageRefused("empty", null);
    }
    try {
      return new Message(
          UUID.fromString(needed(headers, MESSAGE_ID)),
          tenant,
          needed(headers, TYPE),
          Integer.parseInt(needed(headers, SCHEMA_VERSION)),
          Instant.parse(needed(headers, OCCURRED_AT)),
          key,
          value,
          headers.value(Traces.HEADER));
    } catch (IllegalArgumentException | DateTimeException wrong) {
      throw new MessageRefused("bad-header", wrong);
    }
  }

  static boolean belongsTo(@Nullable String key, UUID tenant) {
    String owner = tenant.toString();
    return key != null && (key.equals(owner) || key.startsWith(owner + ":"));
  }

  static @Nullable String value(ConsumerRecord<String, String> record, String name) {
    Header header = record.headers().lastHeader(name);
    return header == null || header.value() == null
        ? null
        : new String(header.value(), StandardCharsets.UTF_8);
  }

  private static UUID tenant(@Nullable String named, @Nullable String key) {
    try {
      UUID tenant = UUID.fromString(named == null ? "" : named);
      if (belongsTo(key, tenant)) {
        return tenant;
      }
    } catch (IllegalArgumentException wrong) {
      throw new MessageRefused(BAD_TENANT, wrong);
    }
    throw new MessageRefused(BAD_TENANT, null);
  }

  private static String needed(Named headers, String name) {
    String value = headers.value(name);
    if (value == null) {
      throw new MessageRefused("bad-header", null);
    }
    return value;
  }
}
