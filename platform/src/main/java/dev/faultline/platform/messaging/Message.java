package dev.faultline.platform.messaging;

import java.time.Instant;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

public record Message(
    UUID id,
    UUID tenantId,
    String type,
    int schemaVersion,
    Instant occurredAt,
    String key,
    String payload,
    @Nullable String trace) {

  public Message(
      UUID id,
      UUID tenantId,
      String type,
      int schemaVersion,
      Instant occurredAt,
      String key,
      String payload) {
    this(id, tenantId, type, schemaVersion, occurredAt, key, payload, null);
  }

  static final JsonMapper JSON = JsonMapper.builder().build();

  public <T> T as(Class<T> type) {
    T data;
    try {
      data = JSON.readValue(payload, type);
    } catch (JacksonException unreadable) {
      throw new MessageRefused("unreadable", unreadable);
    }
    if (data == null) {
      throw new MessageRefused("empty", null);
    }
    return data;
  }
}
