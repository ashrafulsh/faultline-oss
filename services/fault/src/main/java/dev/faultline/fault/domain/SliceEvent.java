package dev.faultline.fault.domain;

import java.time.Instant;
import java.util.UUID;

public record SliceEvent(UUID id, UUID tenantId, Instant receivedAt, String body) {}
