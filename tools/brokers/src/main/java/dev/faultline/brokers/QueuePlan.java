package dev.faultline.brokers;

import java.util.List;
import java.util.regex.Pattern;

public record QueuePlan(String name, List<String> producers, String consumer) {

  private static final Pattern NAME = Pattern.compile("[a-z]+\\.[a-z]+(-[a-z]+)*");
  private static final Pattern SERVICE = Pattern.compile("[a-z]+");

  public QueuePlan {
    producers = producers == null ? List.of() : List.copyOf(producers);
    check(name != null && NAME.matcher(name).matches(), "is no name of a queue: " + name);
    check(!producers.isEmpty(), name + " has no producer");
    producers.forEach(QueuePlan::checkService);
    checkService(consumer);
  }

  String deadLetters() {
    return name + ".dlq";
  }

  private static void checkService(String service) {
    check(
        service != null && SERVICE.matcher(service).matches(),
        "is no name of a service: " + service);
  }

  private static void check(boolean right, String otherwise) {
    if (!right) {
      throw new IllegalArgumentException(otherwise);
    }
  }
}
