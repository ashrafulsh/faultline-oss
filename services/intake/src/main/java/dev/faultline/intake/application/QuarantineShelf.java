package dev.faultline.intake.application;

import dev.faultline.intake.domain.QuarantinedEvent;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public interface QuarantineShelf {

  record Place(Instant receivedAt, UUID id) {}

  List<QuarantinedEvent> newest(Place before, int most);

  void removeBefore(Instant oldest);
}
