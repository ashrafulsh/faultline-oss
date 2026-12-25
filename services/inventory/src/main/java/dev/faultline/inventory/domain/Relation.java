package dev.faultline.inventory.domain;

import java.util.Map;
import java.util.UUID;

public record Relation(
    UUID id, RelationType type, UUID fromId, UUID toId, Map<String, Object> attrs, int version) {}
