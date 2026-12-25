package dev.faultline.platform.messaging;

import dev.faultline.platform.audit.Audit;
import dev.faultline.platform.identity.PlatformEndpoint;
import dev.faultline.platform.identity.SignedInIsEnough;
import dev.faultline.platform.tenancy.Tenant;
import dev.faultline.platform.web.Problems;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.StreamSupport;
import org.apache.kafka.clients.CommonClientConfigs;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.DescribeConfigsOptions;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.OffsetAndTimestamp;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.config.ConfigResource;
import org.apache.kafka.common.config.TopicConfig;
import org.apache.kafka.common.errors.TopicAuthorizationException;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.web.ErrorResponseException;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
class DeadLetterReplay {

  record Wish(
      @Nullable String topic,
      @Nullable Instant from,
      @Nullable Instant to,
      @Nullable Integer limit,
      @Nullable UUID tenantId) {}

  record Result(int replayed, int skipped, @Nullable Instant next) {}

  private static final Logger LOG = LoggerFactory.getLogger(DeadLetterReplay.class);
  private static final int MOST = 1_000;
  private static final Duration PATIENCE = Duration.ofSeconds(10);
  private static final Duration REMEMBERED = Duration.ofDays(7);
  private static final Duration CLOCK_DIFFERENCE = Duration.ofMinutes(1);
  private static final Pattern NAME =
      Pattern.compile("(([a-z]+)\\.[a-z]+(?:-[a-z]+)*\\.v[1-9]\\d?)\\.dlt\\.[a-z]+(?:-[a-z]+)+");

  private final String service;
  private final ConsumerFactory<String, String> readers;
  private final KafkaTemplate<String, String> kafka;
  private final Clock clock;
  private final Supplier<@Nullable Audit> audit;

  DeadLetterReplay(
      String service,
      ConsumerFactory<String, String> readers,
      KafkaTemplate<String, String> kafka,
      Clock clock,
      Supplier<@Nullable Audit> audit) {
    this.service = service;
    this.readers = readers;
    this.kafka = kafka;
    this.clock = clock;
    this.audit = audit;
  }

  @PlatformEndpoint
  @SignedInIsEnough
  @PostMapping("/internal/v1/dead-letters/replay")
  Result replay(@RequestBody Wish wish) {
    Matcher name = NAME.matcher(wish.topic() == null ? "" : wish.topic());
    if (!name.matches() || !name.group(2).equals(service)) {
      throw Problems.invalid(
          "/topic", "Name a dead letter topic of " + service + ", such as x.y.v1.dlt.group.");
    }
    if (wish.from() == null
        || wish.from().isBefore(Instant.EPOCH)
        || wish.from().isAfter(clock.instant())) {
      throw Problems.invalid("/from", "Give a time in the past.");
    }
    if (wish.to() == null || !wish.from().isBefore(wish.to())) {
      throw Problems.invalid("/to", "Give a time later than from.");
    }
    if (wish.limit() == null || wish.limit() < 1 || wish.limit() > MOST) {
      throw Problems.invalid("/limit", "Give a limit from 1 to " + MOST + ".");
    }
    Properties quick = new Properties();
    quick.put(CommonClientConfigs.DEFAULT_API_TIMEOUT_MS_CONFIG, "5000");
    quick.put(CommonClientConfigs.REQUEST_TIMEOUT_MS_CONFIG, "4000");
    try (Consumer<String, String> letters = readers.createConsumer(null, null, null, quick)) {
      if (letters.partitionsFor(wish.topic()).isEmpty()) {
        throw unknown(wish.topic());
      }
      refuseState(name.group(1));
      Audit entries = audit.get();
      if (entries != null) {
        entries.recordAlone(
            Tenant.PLATFORM, "dead-letters.replay-asked", "topic", wish.topic(), wish);
      }
      Result result = replay(wish, name.group(1), letters);
      LOG.info(
          "{} letters of {} are sent again, {} are too old or cannot be read, all: {}",
          result.replayed(),
          wish.topic(),
          result.skipped(),
          result.next() == null);
      return result;
    } catch (TopicAuthorizationException hidden) {
      throw unknown(wish.topic());
    } catch (org.apache.kafka.common.KafkaException
        | org.springframework.kafka.KafkaException away) {
      LOG.warn("the letters of {} cannot be sent again now", wish.topic(), away);
      throw Problems.refusal(
          HttpStatus.SERVICE_UNAVAILABLE,
          "broker-unavailable",
          "Kafka did not take everything. Send the same request again; nothing is done twice.");
    }
  }

  private Result replay(Wish wish, String target, Consumer<String, String> letters) {
    TopicPartition only = new TopicPartition(wish.topic(), 0);
    letters.assign(List.of(only));
    OffsetAndTimestamp first =
        letters.offsetsForTimes(Map.of(only, wish.from().toEpochMilli())).get(only);
    if (first == null) {
      return new Result(0, 0, null);
    }
    letters.seek(only, first.offset());
    long end = letters.endOffsets(List.of(only)).get(only);
    Instant deadline = clock.instant().plus(PATIENCE);
    Instant oldest = clock.instant().minus(REMEMBERED);
    Instant reached = wish.from();
    int replayed = 0;
    int skipped = 0;
    while (letters.position(only) < end) {
      if (clock.instant().isAfter(deadline)) {
        return new Result(replayed, skipped, reached);
      }
      List<ProducerRecord<String, String>> batch = new ArrayList<>();
      for (ConsumerRecord<String, String> letter :
          letters.poll(Duration.ofSeconds(1)).records(only)) {
        Instant setAside = Instant.ofEpochMilli(letter.timestamp());
        boolean isPast = !setAside.isBefore(wish.to().plus(CLOCK_DIFFERENCE));
        boolean isFull = replayed + batch.size() >= wish.limit() && !setAside.equals(reached);
        if (isPast || isFull) {
          send(batch);
          return new Result(replayed + batch.size(), skipped, isPast ? null : setAside);
        }
        reached = setAside;
        if (!setAside.isBefore(wish.to())) {
          continue;
        }
        Message message = read(letter);
        if (message == null || !isRemembered(message.id(), oldest)) {
          skipped++;
        } else if (wish.tenantId() == null || wish.tenantId().equals(message.tenantId())) {
          batch.add(again(target, letter));
        }
      }
      send(batch);
      replayed += batch.size();
    }
    return new Result(replayed, skipped, null);
  }

  private void refuseState(String topic) {
    ConfigResource settings = new ConfigResource(ConfigResource.Type.TOPIC, topic);
    try (Admin admin = Admin.create(readers.getConfigurationProperties())) {
      String cleanup =
          admin
              .describeConfigs(List.of(settings), new DescribeConfigsOptions().timeoutMs(5_000))
              .all()
              .get()
              .get(settings)
              .get(TopicConfig.CLEANUP_POLICY_CONFIG)
              .value();
      if (cleanup.contains(TopicConfig.CLEANUP_POLICY_COMPACT)) {
        throw Problems.refusal(
            HttpStatus.CONFLICT,
            "state-topic",
            topic + " keeps the newest state of each key. An old one would replace it.");
      }
    } catch (InterruptedException stopped) {
      Thread.currentThread().interrupt();
      throw new org.apache.kafka.common.KafkaException(stopped);
    } catch (ExecutionException failure) {
      throw new org.apache.kafka.common.KafkaException(failure.getCause());
    }
  }

  private static boolean isRemembered(UUID message, Instant oldest) {
    return message.version() == 7
        && !Instant.ofEpochMilli(message.getMostSignificantBits() >>> 16).isBefore(oldest);
  }

  private void send(List<ProducerRecord<String, String>> batch) {
    List<? extends CompletableFuture<?>> answers = batch.stream().map(kafka::send).toList();
    kafka.flush();
    answers.stream()
        .filter(CompletableFuture::isCompletedExceptionally)
        .findFirst()
        .ifPresent(
            refused -> {
              throw new org.springframework.kafka.KafkaException(
                  "not taken", refused.exceptionNow());
            });
  }

  private static @Nullable Message read(ConsumerRecord<String, String> letter) {
    try {
      return Headers.read(letter);
    } catch (MessageRefused hopeless) {
      return null;
    }
  }

  private static ProducerRecord<String, String> again(
      String target, ConsumerRecord<String, String> letter) {
    return new ProducerRecord<>(
        target,
        null,
        letter.key(),
        letter.value(),
        StreamSupport.stream(letter.headers().spliterator(), false)
            .filter(header -> !header.key().startsWith("dlt-"))
            .toList());
  }

  private static ErrorResponseException unknown(String topic) {
    return Problems.refusal(
        HttpStatus.NOT_FOUND, "topic-unknown", "There is no topic " + topic + ".");
  }
}
