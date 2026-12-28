package dev.faultline.intake;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import tools.jackson.databind.node.ObjectNode;

public final class VesMessages {

  private static final AtomicInteger NUMBER = new AtomicInteger();

  private VesMessages() {}

  public static ObjectNode fault() {
    return Calls.JSON
        .valueToTree(
            Map.of(
                "commonEventHeader",
                header("fault"),
                "faultFields",
                Map.of(
                    "faultFieldsVersion",
                    "4.0",
                    "alarmCondition",
                    "cellDown",
                    "eventSeverity",
                    "MAJOR",
                    "eventSourceType",
                    "other",
                    "specificProblem",
                    "Zelle außer Betrieb",
                    "vfStatus",
                    "Active")))
        .asObject();
  }

  public static ObjectNode of(String domain) {
    return Calls.JSON.valueToTree(Map.of("commonEventHeader", header(domain))).asObject();
  }

  public static String single(ObjectNode event) {
    return Calls.JSON.writeValueAsString(Map.of("event", event));
  }

  public static String batch(List<ObjectNode> events) {
    return Calls.JSON.writeValueAsString(Map.of("eventList", events));
  }

  private static Map<String, Object> header(String domain) {
    return Map.ofEntries(
        Map.entry("version", "4.1"),
        Map.entry("vesEventListenerVersion", "7.2.1"),
        Map.entry("domain", domain),
        Map.entry("eventName", "Test_" + domain),
        Map.entry("eventId", "event-" + NUMBER.incrementAndGet()),
        Map.entry("sequence", 3),
        Map.entry("priority", "Normal"),
        Map.entry("reportingEntityName", "NR-GNB-031"),
        Map.entry("sourceName", "NR-GNB-031"),
        Map.entry("startEpochMicrosec", 1_798_761_600_000_000L),
        Map.entry("lastEpochMicrosec", 1_798_761_600_000_001L));
  }
}
