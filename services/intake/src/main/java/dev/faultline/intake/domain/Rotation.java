package dev.faultline.intake.domain;

import java.time.Instant;

public record Rotation(String userName, Instant until, int sources, int seenSources) {}
