package dev.faultline.intake.application;

import dev.faultline.intake.domain.SourceEvent;

public interface EventPublisher {

  void publish(SourceEvent event, Receipt receipt);

  record Receipt(long heldBytes, Runnable whenStored) {

    public static final Receipt NONE = new Receipt(0, () -> {});
  }
}
