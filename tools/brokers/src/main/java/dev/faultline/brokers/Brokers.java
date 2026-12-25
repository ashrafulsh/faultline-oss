package dev.faultline.brokers;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ExecutionException;
import java.util.stream.Stream;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.AdminClientConfig;

public final class Brokers {

  private static final String KAFKA = "kafka_";

  private Brokers() {}

  public static void main(String[] arguments)
      throws IOException, ExecutionException, InterruptedException {
    if (arguments.length != 2) {
      throw new IllegalArgumentException(
          "usage: brokers <address of Kafka> <folder of secrets>, or brokers rabbitmq <folder>");
    }
    Path secrets = Path.of(arguments[1]);
    if ("rabbitmq".equals(arguments[0])) {
      System.out.println(
          RabbitDefinitions.of(QueueList.ofTheProduct(), passwords(secrets, "rabbitmq_")));
      return;
    }
    try (Admin kafka =
        Admin.create(Map.of(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, arguments[0]))) {
      System.out.println(
          new KafkaSetup(kafka).apply(TopicList.ofTheProduct(), passwords(secrets, KAFKA)));
    }
  }

  static Map<String, String> passwords(Path secrets, String prefix) throws IOException {
    List<Path> files;
    try (Stream<Path> all = Files.list(secrets)) {
      files =
          all.filter(file -> file.getFileName().toString().startsWith(prefix))
              .filter(file -> !file.endsWith("rabbitmq_definitions"))
              .toList();
    }
    if (files.isEmpty()) {
      throw new IllegalArgumentException("no password of a service in " + secrets);
    }
    Map<String, String> passwords = new TreeMap<>();
    for (Path file : files) {
      String password = Files.readString(file).strip();
      if (password.length() < 32) {
        throw new IllegalArgumentException(file.getFileName() + " is shorter than 32 characters");
      }
      passwords.put(file.getFileName().toString().substring(prefix.length()), password);
    }
    return passwords;
  }
}
