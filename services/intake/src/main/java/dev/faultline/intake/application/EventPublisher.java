package dev.faultline.intake.application;

import dev.faultline.intake.domain.RawEvent;
import dev.faultline.intake.domain.SourceEvent;

public interface EventPublisher {

  void publish(RawEvent event);

  void publish(SourceEvent event);
}
