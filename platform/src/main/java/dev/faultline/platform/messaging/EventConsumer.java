package dev.faultline.platform.messaging;

import java.util.List;

public interface EventConsumer {

  String group();

  String topic();

  void handle(List<Message> messages);

  default boolean skipsEmptyRecords() {
    return false;
  }
}
