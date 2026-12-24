package dev.faultline.brokers;

import java.io.InputStream;
import java.util.List;
import java.util.stream.Stream;

public record QueueList(List<QueuePlan> queues) {

  public QueueList {
    queues = List.copyOf(queues);
    Yaml.refuseTwice(queues.stream().map(QueuePlan::name));
  }

  public static QueueList ofTheProduct() {
    return read(QueueList.class.getResourceAsStream("/queues.yaml"));
  }

  public static QueueList read(InputStream yaml) {
    return Yaml.read(yaml, QueueList.class);
  }

  public QueueList and(QueueList others) {
    return new QueueList(Stream.concat(queues.stream(), others.queues().stream()).toList());
  }
}
