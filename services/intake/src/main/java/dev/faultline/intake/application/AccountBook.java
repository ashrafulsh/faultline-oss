package dev.faultline.intake.application;

import dev.faultline.intake.domain.Loss;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

public interface AccountBook {

  record Line(
      Instant minute,
      long received,
      long published,
      long folded,
      long spooled,
      long rejected,
      long dropped,
      boolean gap) {}

  record Lost(
      UUID id,
      @Nullable UUID source,
      @Nullable String sourceName,
      Loss.Reason reason,
      Instant from,
      Instant to,
      @Nullable Long count) {}

  List<Line> perMinute(Instant from, Instant to, @Nullable UUID source);

  record Unowned(Instant minute, long unregistered, long damaged, long droppedByTheSystem) {}

  List<Unowned> unowned(Instant from, Instant to);

  List<Lost> losses(Instant from, Instant to);
}
