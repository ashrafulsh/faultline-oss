package dev.faultline.intake.application;

import dev.faultline.intake.domain.SourceEvent;
import java.util.List;

public interface EventPublisher {

  void publish(SourceEvent event, Receipt receipt);

  record Receipt(long heldBytes, Runnable whenStored, Runnable whenLost) {

    public static final Receipt NONE = new Receipt(0, () -> {}, () -> {});

    static Receipt ofAll(List<Receipt> all) {
      List<Receipt> awaited = all.stream().filter(one -> one != NONE).toList();
      return switch (awaited.size()) {
        case 0 -> NONE;
        case 1 -> awaited.getFirst();
        default ->
            new Receipt(
                awaited.stream().mapToLong(Receipt::heldBytes).sum(),
                () -> awaited.forEach(one -> one.whenStored().run()),
                () -> awaited.forEach(one -> one.whenLost().run()));
      };
    }
  }
}
