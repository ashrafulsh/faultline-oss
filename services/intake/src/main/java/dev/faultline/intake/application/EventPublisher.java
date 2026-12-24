package dev.faultline.intake.application;

import dev.faultline.intake.domain.RawEvent;

public interface EventPublisher {

  void publish(RawEvent event);
}
