package dev.faultline.spikes;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.stream.Collectors;

final class Report {

  private final Map<String, Object> values = new LinkedHashMap<>();
  private boolean passed = true;

  Report(String spike) {
    values.put("spike", spike);
  }

  Report value(String name, Object value) {
    values.put(name, value);
    return this;
  }

  Report expect(String name, Object value, boolean holds) {
    passed &= holds;
    return value(name, value);
  }

  void print() {
    values.put("result", passed ? "PASS" : "FAIL");
    System.out.println(
        values.entrySet().stream()
            .map(entry -> "\"" + entry.getKey() + "\":" + json(entry.getValue()))
            .collect(Collectors.joining(",", "{", "}")));
  }

  private static String json(Object value) {
    return value instanceof Number || value instanceof Boolean
        ? String.valueOf(value)
        : "\"" + String.valueOf(value).replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
  }
}
