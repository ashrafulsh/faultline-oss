package dev.faultline.platform.messaging;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

interface Sender {

  record Row(
      long seq,
      UUID id,
      UUID tenantId,
      String topic,
      String key,
      String type,
      String payload,
      Map<String, String> headers) {}

  record Refused(String topic, @Nullable String key, long from) {}

  record Result(List<Row> sent, List<Refused> refused) {}

  Result send(List<Row> rows);
}
