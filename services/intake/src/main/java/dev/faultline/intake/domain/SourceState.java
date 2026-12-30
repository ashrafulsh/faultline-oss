package dev.faultline.intake.domain;

import java.time.Instant;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

public record SourceState(
    UUID source, Word state, @Nullable Instant since, @Nullable Instant lastSeenAt) {

  public enum Word {
    UP,
    SILENT,
    UNKNOWN
  }
}
