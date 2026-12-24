package dev.faultline.brokers;

import java.io.InputStream;
import java.util.List;
import java.util.stream.Stream;

public record TopicList(List<TopicPlan> topics) {

  public TopicList {
    topics = List.copyOf(topics);
    Yaml.refuseTwice(topics.stream().map(TopicPlan::name));
  }

  public static TopicList ofTheProduct() {
    return read(TopicList.class.getResourceAsStream("/topics.yaml"));
  }

  public static TopicList read(InputStream yaml) {
    return Yaml.read(yaml, TopicList.class);
  }

  public TopicList and(TopicList others) {
    return new TopicList(Stream.concat(topics.stream(), others.topics().stream()).toList());
  }
}
