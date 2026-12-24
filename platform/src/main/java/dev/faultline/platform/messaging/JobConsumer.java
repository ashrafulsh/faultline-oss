package dev.faultline.platform.messaging;

public interface JobConsumer {

  String queue();

  void handle(Message job);
}
