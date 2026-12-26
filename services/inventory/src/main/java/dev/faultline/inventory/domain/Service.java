package dev.faultline.inventory.domain;

import java.time.Instant;
import java.util.UUID;

public record Service(
    UUID id, ServicePlan plan, int version, Instant createdAt, Instant updatedAt) {}
