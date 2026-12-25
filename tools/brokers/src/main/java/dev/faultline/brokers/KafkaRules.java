package dev.faultline.brokers;

import dev.faultline.brokers.TopicPlan.Reader;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.apache.kafka.common.acl.AccessControlEntry;
import org.apache.kafka.common.acl.AclBinding;
import org.apache.kafka.common.acl.AclOperation;
import org.apache.kafka.common.acl.AclPermissionType;
import org.apache.kafka.common.resource.PatternType;
import org.apache.kafka.common.resource.ResourcePattern;
import org.apache.kafka.common.resource.ResourceType;

final class KafkaRules {

  private KafkaRules() {}

  static Set<AclBinding> of(TopicList list) {
    return list.topics().stream()
        .flatMap(
            topic ->
                Stream.concat(
                    ofTheOwner(topic),
                    topic.everyReader().flatMap(reader -> ofTheReader(topic, reader))))
        .collect(Collectors.toUnmodifiableSet());
  }

  private static Stream<AclBinding> ofTheOwner(TopicPlan topic) {
    ResourcePattern transactions =
        new ResourcePattern(
            ResourceType.TRANSACTIONAL_ID, topic.owner() + "-", PatternType.PREFIXED);
    ResourcePattern deadLetters =
        new ResourcePattern(ResourceType.TOPIC, topic.name() + ".dlt.", PatternType.PREFIXED);
    return Stream.of(
        allow(topic.owner(), AclOperation.WRITE, literal(ResourceType.TOPIC, topic.name())),
        allow(
            topic.owner(),
            AclOperation.DESCRIBE_CONFIGS,
            literal(ResourceType.TOPIC, topic.name())),
        allow(topic.owner(), AclOperation.READ, deadLetters),
        allow(topic.owner(), AclOperation.WRITE, transactions));
  }

  private static Stream<AclBinding> ofTheReader(TopicPlan topic, Reader reader) {
    ResourcePattern group =
        reader.isOnePerInstance()
            ? new ResourcePattern(
                ResourceType.GROUP, reader.groupOrItsBeginning(), PatternType.PREFIXED)
            : literal(ResourceType.GROUP, reader.group());
    Stream<AclBinding> reading =
        Stream.of(
            allow(reader.service(), AclOperation.READ, literal(ResourceType.TOPIC, topic.name())),
            allow(reader.service(), AclOperation.READ, group));
    return reader.isOnePerInstance()
        ? reading
        : Stream.concat(
            reading,
            Stream.of(
                allow(
                    reader.service(),
                    AclOperation.WRITE,
                    literal(ResourceType.TOPIC, topic.deadLettersOf(reader)))));
  }

  private static ResourcePattern literal(ResourceType type, String name) {
    return new ResourcePattern(type, name, PatternType.LITERAL);
  }

  private static AclBinding allow(
      String service, AclOperation operation, ResourcePattern resource) {
    return new AclBinding(
        resource,
        new AccessControlEntry("User:" + service, "*", operation, AclPermissionType.ALLOW));
  }
}
