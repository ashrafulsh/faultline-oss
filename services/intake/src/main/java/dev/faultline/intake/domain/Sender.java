package dev.faultline.intake.domain;

import java.util.UUID;

public record Sender(UUID tenant, UUID source, UUID element, UUID binding) {}
