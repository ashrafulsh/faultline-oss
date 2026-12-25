package dev.faultline.brokers;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.AlterConfigOp;
import org.apache.kafka.clients.admin.ConfigEntry;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.admin.ScramCredentialInfo;
import org.apache.kafka.clients.admin.ScramMechanism;
import org.apache.kafka.clients.admin.TopicDescription;
import org.apache.kafka.clients.admin.UserScramCredentialAlteration;
import org.apache.kafka.clients.admin.UserScramCredentialDeletion;
import org.apache.kafka.clients.admin.UserScramCredentialUpsertion;
import org.apache.kafka.common.acl.AclBinding;
import org.apache.kafka.common.acl.AclBindingFilter;
import org.apache.kafka.common.config.ConfigResource;
import org.apache.kafka.common.config.TopicConfig;

public final class KafkaSetup {

  private static final Duration DEAD_LETTERS_KEPT = Duration.ofDays(14);
  private static final Duration SEGMENT = Duration.ofDays(1);
  private static final String MOST_BYTES = Long.toString(1L << 30);
  private static final String SEGMENT_BYTES = Long.toString(1L << 27);
  private static final int ITERATIONS = 4_096;
  private static final Duration BETWEEN_LOOKS = Duration.ofMillis(100);
  private static final int MOST_LOOKS = 300;

  private final Admin kafka;

  public KafkaSetup(Admin kafka) {
    this.kafka = kafka;
  }

  public String apply(TopicList list, Map<String, String> passwords)
      throws ExecutionException, InterruptedException {
    List<NewTopic> topics = list.topics().stream().flatMap(KafkaSetup::topicsOf).toList();
    int made = makeTopics(topics);
    setPasswords(passwords);
    Set<AclBinding> wanted = KafkaRules.of(list);
    int rules = setRules(wanted);
    waitUntilTheBrokerFollows(wanted);
    return "Kafka: %d topics, %d of them new; %d rules changed; logins of %s"
        .formatted(topics.size(), made, rules, passwords.keySet().stream().sorted().toList());
  }

  private static Stream<NewTopic> topicsOf(TopicPlan plan) {
    Map<String, String> settings =
        plan.days() == null
            ? Map.of(
                TopicConfig.CLEANUP_POLICY_CONFIG,
                TopicConfig.CLEANUP_POLICY_COMPACT,
                TopicConfig.SEGMENT_MS_CONFIG,
                millis(SEGMENT))
            : kept(Duration.ofDays(plan.days()));
    return Stream.concat(
        Stream.of(new NewTopic(plan.name(), plan.partitions(), (short) 1).configs(settings)),
        plan.everyReader()
            .filter(Predicate.not(TopicPlan.Reader::isOnePerInstance))
            .map(
                reader ->
                    new NewTopic(plan.deadLettersOf(reader), 1, (short) 1)
                        .configs(kept(DEAD_LETTERS_KEPT))));
  }

  private static Map<String, String> kept(Duration time) {
    return Map.of(
        TopicConfig.CLEANUP_POLICY_CONFIG,
        TopicConfig.CLEANUP_POLICY_DELETE,
        TopicConfig.RETENTION_MS_CONFIG,
        millis(time),
        TopicConfig.RETENTION_BYTES_CONFIG,
        MOST_BYTES,
        TopicConfig.SEGMENT_BYTES_CONFIG,
        SEGMENT_BYTES,
        TopicConfig.SEGMENT_MS_CONFIG,
        millis(SEGMENT));
  }

  private int makeTopics(List<NewTopic> wanted) throws ExecutionException, InterruptedException {
    Set<String> there = kafka.listTopics().names().get();
    List<NewTopic> missing =
        wanted.stream().filter(topic -> !there.contains(topic.name())).toList();
    List<NewTopic> known = wanted.stream().filter(topic -> there.contains(topic.name())).toList();
    refuseOtherPartitions(known);
    kafka.createTopics(missing).all().get();
    kafka.incrementalAlterConfigs(settingsOf(known)).all().get();
    return missing.size();
  }

  private void refuseOtherPartitions(List<NewTopic> known)
      throws ExecutionException, InterruptedException {
    Map<String, TopicDescription> found =
        kafka.describeTopics(known.stream().map(NewTopic::name).toList()).allTopicNames().get();
    List<String> different =
        known.stream()
            .filter(topic -> found.get(topic.name()).partitions().size() != topic.numPartitions())
            .map(NewTopic::name)
            .toList();
    if (!different.isEmpty()) {
      throw new IllegalStateException(
          "another number of partitions would mix up the order of the keys: " + different);
    }
  }

  private static Map<ConfigResource, Collection<AlterConfigOp>> settingsOf(List<NewTopic> topics) {
    return topics.stream()
        .collect(
            Collectors.toMap(
                topic -> new ConfigResource(ConfigResource.Type.TOPIC, topic.name()),
                topic ->
                    topic.configs().entrySet().stream()
                        .map(
                            setting ->
                                new AlterConfigOp(
                                    new ConfigEntry(setting.getKey(), setting.getValue()),
                                    AlterConfigOp.OpType.SET))
                        .toList()));
  }

  private int setRules(Set<AclBinding> wanted) throws ExecutionException, InterruptedException {
    Set<AclBinding> there = rules();
    List<AclBinding> missing = wanted.stream().filter(Predicate.not(there::contains)).toList();
    List<AclBindingFilter> tooMany =
        there.stream().filter(Predicate.not(wanted::contains)).map(AclBinding::toFilter).toList();
    kafka.createAcls(missing).all().get();
    kafka.deleteAcls(tooMany).all().get();
    return missing.size() + tooMany.size();
  }

  private Set<AclBinding> rules() throws ExecutionException, InterruptedException {
    return new HashSet<>(kafka.describeAcls(AclBindingFilter.ANY).values().get());
  }

  private void waitUntilTheBrokerFollows(Set<AclBinding> wanted)
      throws ExecutionException, InterruptedException {
    for (int look = 0; !rules().equals(wanted); look++) {
      if (look == MOST_LOOKS) {
        throw new IllegalStateException("Kafka does not apply the new rules");
      }
      Thread.sleep(BETWEEN_LOOKS);
    }
  }

  private void setPasswords(Map<String, String> passwords)
      throws ExecutionException, InterruptedException {
    ScramCredentialInfo kind = new ScramCredentialInfo(ScramMechanism.SCRAM_SHA_512, ITERATIONS);
    Stream<UserScramCredentialAlteration> wanted =
        passwords.entrySet().stream()
            .map(
                login ->
                    new UserScramCredentialUpsertion(
                        login.getKey(), kind, login.getValue().getBytes(StandardCharsets.UTF_8)));
    Stream<UserScramCredentialAlteration> tooMany =
        kafka.describeUserScramCredentials().all().get().keySet().stream()
            .filter(Predicate.not(passwords::containsKey))
            .map(user -> new UserScramCredentialDeletion(user, ScramMechanism.SCRAM_SHA_512));
    kafka.alterUserScramCredentials(Stream.concat(wanted, tooMany).toList()).all().get();
  }

  private static String millis(Duration time) {
    return Long.toString(time.toMillis());
  }
}
