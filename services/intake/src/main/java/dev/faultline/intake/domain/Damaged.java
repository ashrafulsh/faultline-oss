package dev.faultline.intake.domain;

import java.nio.charset.StandardCharsets;
import java.time.DateTimeException;
import java.time.Instant;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

public record Damaged(UUID tenant, UUID source, @Nullable Instant at) {

  private static final UUID NOBODY = new UUID(0, 0);
  private static final Damaged UNKNOWN = new Damaged(NOBODY, NOBODY, null);
  private static final Pattern TENANT = field("tenantId", "([0-9a-f-]{36})");
  private static final Pattern SOURCE = field("sourceId", "([0-9a-f-]{36})");
  private static final Pattern RECEIVED = field("receivedAt", "([0-9TZ:.-]{20,30})");

  public static Damaged of(byte[] content) {
    String text = new String(content, StandardCharsets.ISO_8859_1);
    Matcher tenant = TENANT.matcher(text);
    Matcher source = SOURCE.matcher(text);
    Matcher received = RECEIVED.matcher(text);
    if (!tenant.find() || !source.find() || !received.find()) {
      return UNKNOWN;
    }
    try {
      return new Damaged(
          UUID.fromString(tenant.group(1)),
          UUID.fromString(source.group(1)),
          Instant.parse(received.group(1)));
    } catch (IllegalArgumentException | DateTimeException unreadable) {
      return UNKNOWN;
    }
  }

  private static Pattern field(String name, String value) {
    return Pattern.compile("\"" + name + "\":\"" + value + "\"");
  }
}
