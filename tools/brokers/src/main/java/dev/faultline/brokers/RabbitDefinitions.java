package dev.faultline.brokers;

import static java.nio.charset.StandardCharsets.UTF_8;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

public final class RabbitDefinitions {

  private static final JsonMapper JSON =
      JsonMapper.builder().enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS).build();

  static final String OPERATOR = "operator";
  static final String DEAD = "dead";

  private static final String HOST = "faultline";
  private static final String NOTHING = "^$";
  private static final int SALT_BYTES = 4;
  private static final int REPEATS = 8;
  private static final Duration FIRST_RETRY = Duration.ofSeconds(5);
  private static final Duration LONGEST_RETRY = Duration.ofMinutes(5);

  private RabbitDefinitions() {}

  public static String of(QueueList list, Map<String, String> passwords) {
    return of(list, passwords, FIRST_RETRY, LONGEST_RETRY);
  }

  public static String of(
      QueueList list, Map<String, String> passwords, Duration firstRetry, Duration longestRetry) {
    Map<String, Object> all = new LinkedHashMap<>();
    all.put(
        "users",
        passwords.entrySet().stream()
            .sorted(Map.Entry.comparingByKey())
            .map(login -> user(login.getKey(), login.getValue()))
            .toList());
    all.put("vhosts", List.of(Map.of("name", HOST)));
    all.put(
        "permissions",
        passwords.keySet().stream().sorted().map(service -> rights(list, service)).toList());
    all.put(
        "exchanges",
        Stream.concat(
                Stream.of(exchange(DEAD, true)),
                list.queues().stream().map(queue -> exchange(queue.name(), false)))
            .toList());
    all.put(
        "queues",
        list.queues().stream()
            .flatMap(
                queue -> Stream.of(queue(queue, firstRetry, longestRetry), deadLettersOf(queue)))
            .toList());
    all.put(
        "bindings",
        list.queues().stream()
            .flatMap(
                queue ->
                    Stream.of(
                        binding(queue.name(), queue.name()), binding(DEAD, queue.deadLetters())))
            .toList());
    return JSON.writeValueAsString(all);
  }

  private static Map<String, Object> user(String name, String password) {
    return Map.of(
        "name",
        name,
        "password_hash",
        hash(name, password),
        "hashing_algorithm",
        "rabbit_password_hashing_sha256",
        "tags",
        OPERATOR.equals(name) ? List.of("monitoring") : List.of());
  }

  static String hash(String name, String password) {
    byte[] salt = Arrays.copyOf(sha256((name + ":" + password).getBytes(UTF_8)), SALT_BYTES);
    byte[] secret = password.getBytes(UTF_8);
    byte[] salted = Arrays.copyOf(salt, SALT_BYTES + secret.length);
    System.arraycopy(secret, 0, salted, SALT_BYTES, secret.length);
    byte[] digest = sha256(salted);
    byte[] whole = Arrays.copyOf(salt, SALT_BYTES + digest.length);
    System.arraycopy(digest, 0, whole, SALT_BYTES, digest.length);
    return Base64.getEncoder().encodeToString(whole);
  }

  private static byte[] sha256(byte[] text) {
    try {
      return MessageDigest.getInstance("SHA-256").digest(text);
    } catch (NoSuchAlgorithmException impossible) {
      throw new IllegalStateException(impossible);
    }
  }

  private static Map<String, Object> rights(QueueList list, String service) {
    return Map.of(
        "user", service,
        "vhost", HOST,
        "configure", NOTHING,
        "write", names(list, queue -> queue.producers().contains(service)),
        "read", names(list, queue -> queue.consumer().equals(service)));
  }

  private static String names(QueueList list, Predicate<QueuePlan> wanted) {
    String names =
        list.queues().stream()
            .filter(wanted)
            .map(queue -> queue.name().replace(".", "\\."))
            .collect(Collectors.joining("|"));
    return names.isEmpty() ? NOTHING : "^(" + names + ")$";
  }

  private static Map<String, Object> exchange(String name, boolean internal) {
    return Map.of(
        "name",
        name,
        "vhost",
        HOST,
        "type",
        "direct",
        "durable",
        true,
        "auto_delete",
        false,
        "internal",
        internal,
        "arguments",
        Map.of());
  }

  private static Map<String, Object> queue(
      QueuePlan queue, Duration firstRetry, Duration longestRetry) {
    return queue(
        queue.name(),
        Map.of(
            "x-queue-type",
            "quorum",
            "x-delivery-limit",
            REPEATS,
            "x-delayed-retry-type",
            "failed",
            "x-delayed-retry-min",
            firstRetry.toMillis(),
            "x-delayed-retry-max",
            longestRetry.toMillis(),
            "x-dead-letter-exchange",
            DEAD,
            "x-dead-letter-routing-key",
            queue.deadLetters(),
            "x-dead-letter-strategy",
            "at-least-once",
            "x-overflow",
            "reject-publish"));
  }

  private static Map<String, Object> deadLettersOf(QueuePlan queue) {
    return queue(queue.deadLetters(), Map.of("x-queue-type", "quorum", "x-delivery-limit", -1));
  }

  private static Map<String, Object> queue(String name, Map<String, Object> arguments) {
    return Map.of(
        "name", name,
        "vhost", HOST,
        "durable", true,
        "auto_delete", false,
        "arguments", arguments);
  }

  private static Map<String, Object> binding(String exchange, String queue) {
    return Map.of(
        "source", exchange,
        "vhost", HOST,
        "destination", queue,
        "destination_type", "queue",
        "routing_key", queue,
        "arguments", Map.of());
  }
}
