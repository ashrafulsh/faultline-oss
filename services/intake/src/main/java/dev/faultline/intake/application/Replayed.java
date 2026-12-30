package dev.faultline.intake.application;

import dev.faultline.intake.domain.Damaged;
import dev.faultline.intake.domain.SourceEvent;
import java.util.List;

public record Replayed(
    String lane,
    List<SourceEvent> published,
    List<SourceEvent> refused,
    List<Damaged> damaged,
    SpoolPosition position) {

  public int lost() {
    return refused.stream().mapToInt(SourceEvent::repeatCount).sum() + damaged.size();
  }
}
