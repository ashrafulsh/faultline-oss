package dev.faultline.platform.messaging;

import java.time.Instant;
import org.jspecify.annotations.Nullable;

public record Event(
    String topic,
    String key,
    String type,
    int schemaVersion,
    Instant occurredAt,
    @Nullable Object data) {}
