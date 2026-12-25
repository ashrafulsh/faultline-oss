package dev.faultline.platform.telemetry;

import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.ThrowableProxyUtil;
import dev.faultline.platform.tenancy.TenantContext;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.slf4j.event.KeyValuePair;
import org.springframework.boot.json.JsonWriter;
import org.springframework.boot.logging.structured.StructuredLogFormatter;
import org.springframework.core.env.Environment;

public final class LogFormat implements StructuredLogFormatter<ILoggingEvent> {

  private static final String EVENT = "event";
  private static final int LONGEST = 16_000;
  private static final JsonWriter<Map<String, Object>> JSON = JsonWriter.standard();

  private final String service;

  public LogFormat(Environment environment) {
    service = environment.getProperty("spring.application.name", "faultline");
  }

  @Override
  public String format(ILoggingEvent said) {
    Map<String, Object> line = new LinkedHashMap<>();
    line.put("ts", said.getInstant().toString());
    line.put("level", said.getLevel().toString());
    line.put("service", service);
    putIfThere(line, "traceId", said.getMDCPropertyMap().get("traceId"));
    putIfThere(line, "tenantId", TenantContext.current().map(UUID::toString).orElse(null));
    line.put(EVENT, shortName(said.getLoggerName()));
    line.put("msg", clean(said.getFormattedMessage()));
    if (said.getThrowableProxy() != null) {
      line.put("error", clean(ThrowableProxyUtil.asString(said.getThrowableProxy())));
    }
    List<KeyValuePair> pairs = said.getKeyValuePairs();
    if (pairs != null) {
      pairs.forEach(pair -> line.put(pair.key, value(pair)));
    }
    return JSON.writeToString(line) + "\n";
  }

  private static Object value(KeyValuePair pair) {
    if (Redaction.isSecret(pair.key)) {
      return Redaction.MASK;
    }
    return pair.value instanceof Number || pair.value instanceof Boolean
        ? pair.value
        : clean(String.valueOf(pair.value));
  }

  private static String clean(String text) {
    String clean = Redaction.clean(text);
    return clean.length() <= LONGEST
        ? clean
        : clean.substring(0, LONGEST / 2) + " ... " + clean.substring(clean.length() - LONGEST / 2);
  }

  private static String shortName(String logger) {
    return logger.substring(logger.lastIndexOf('.') + 1);
  }

  private static void putIfThere(Map<String, Object> line, String name, @Nullable String value) {
    if (value != null) {
      line.put(name, value);
    }
  }
}
