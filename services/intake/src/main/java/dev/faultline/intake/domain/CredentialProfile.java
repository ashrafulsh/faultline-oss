package dev.faultline.intake.domain;

import java.time.Instant;
import java.util.UUID;

public record CredentialProfile(
    UUID id, Login login, boolean inUse, int version, Instant createdAt, Instant updatedAt) {}
