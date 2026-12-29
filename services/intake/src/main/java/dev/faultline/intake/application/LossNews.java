package dev.faultline.intake.application;

import dev.faultline.intake.domain.Loss;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public interface LossNews {

  record Unannounced(UUID id, Instant changedAt, Loss loss) {}

  List<Unannounced> unannounced(Instant endedBefore, int most);

  void announced(List<Unannounced> done);
}
