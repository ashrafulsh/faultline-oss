package dev.faultline.brokers;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.dataformat.yaml.YAMLMapper;

public record TopicList(List<TopicPlan> topics) {

  private static final YAMLMapper YAML =
      YAMLMapper.builder().enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES).build();

  public TopicList {
    topics = List.copyOf(topics);
    Set<String> names = new HashSet<>();
    topics.forEach(
        topic -> {
          if (!names.add(topic.name())) {
            throw new IllegalArgumentException(topic.name() + " stands there twice");
          }
        });
  }

  public static TopicList ofTheProduct() {
    return read(TopicList.class.getResourceAsStream("/topics.yaml"));
  }

  public static TopicList read(InputStream yaml) {
    try (yaml) {
      return YAML.readValue(yaml, TopicList.class);
    } catch (IOException unreadable) {
      throw new UncheckedIOException(unreadable);
    }
  }

  public TopicList and(TopicList others) {
    return new TopicList(Stream.concat(topics.stream(), others.topics().stream()).toList());
  }
}
