package dev.faultline.platform.messaging;

import java.time.Instant;

public record Event(
    String topic, String key, String type, int schemaVersion, Instant occurredAt, Object data) {}
