package dev.faultline.inventory;

import dev.faultline.platformtest.LocalService;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.StringDeserializer;

final class TopicRecords {

  private TopicRecords() {}

  static List<ConsumerRecord<String, String>> of(String topic, UUID tenant, String id) {
    Map<String, Object> login = new HashMap<>(LocalService.kafka().loginOf("admin"));
    login.put("isolation.level", "read_committed");
    try (KafkaConsumer<String, String> reader =
        new KafkaConsumer<>(login, new StringDeserializer(), new StringDeserializer())) {
      List<TopicPartition> partitions =
          reader.partitionsFor(topic).stream()
              .map(part -> new TopicPartition(topic, part.partition()))
              .toList();
      reader.assign(partitions);
      reader.seekToBeginning(partitions);
      Map<TopicPartition, Long> ends = reader.endOffsets(partitions);
      List<ConsumerRecord<String, String>> found = new ArrayList<>();
      while (partitions.stream().anyMatch(part -> reader.position(part) < ends.get(part))) {
        reader.poll(Duration.ofSeconds(1)).records(topic).forEach(found::add);
      }
      return found.stream().filter(record -> record.key().equals(tenant + ":" + id)).toList();
    }
  }
}
