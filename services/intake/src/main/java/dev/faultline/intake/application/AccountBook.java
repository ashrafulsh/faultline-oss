package dev.faultline.intake.application;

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

  List<Line> perMinute(Instant from, Instant to, @Nullable UUID source);
}
