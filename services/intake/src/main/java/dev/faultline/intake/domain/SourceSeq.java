package dev.faultline.intake.domain;

public record SourceSeq(Integer boots, Long ticks, Long sequence, String eventId) {}
