package dev.faultline.intake.application;

import dev.faultline.intake.domain.QuarantinedEvent;
import java.util.Collection;

public interface QuarantineStore {

  void add(Collection<QuarantinedEvent> events);
}
