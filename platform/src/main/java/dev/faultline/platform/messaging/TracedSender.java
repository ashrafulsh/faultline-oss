package dev.faultline.platform.messaging;

import dev.faultline.platform.telemetry.Traces;
import dev.faultline.platform.telemetry.Traces.Sending;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

record TracedSender(String system, Sender sender, Traces traces) implements Sender {

  private record Work(String topic, String parent) {}

  @Override
  public Result send(List<Row> rows) {
    Map<Work, Sending> open = new HashMap<>();
    List<Row> traced = rows.stream().map(row -> traced(row, open)).toList();
    Set<Work> arrived = new HashSet<>();
    try {
      Result result = sender.send(traced);
      Set<UUID> sent = result.sent().stream().map(Row::id).collect(Collectors.toSet());
      rows.stream()
          .filter(row -> sent.contains(row.id()) && row.headers().containsKey(Traces.HEADER))
          .forEach(row -> arrived.add(workOf(row)));
      return result;
    } finally {
      open.forEach((work, sending) -> sending.end(arrived.contains(work)));
    }
  }

  private Row traced(Row row, Map<Work, Sending> open) {
    if (!row.headers().containsKey(Traces.HEADER)) {
      return row;
    }
    Work work = workOf(row);
    Map<String, String> headers = new HashMap<>(row.headers());
    headers.put(
        Traces.HEADER,
        open.computeIfAbsent(work, first -> traces.sending(system, first.topic(), first.parent()))
            .header());
    return new Row(
        row.seq(),
        row.id(),
        row.tenantId(),
        row.topic(),
        row.key(),
        row.type(),
        row.payload(),
        headers);
  }

  private static Work workOf(Row row) {
    return new Work(row.topic(), row.headers().get(Traces.HEADER));
  }
}
