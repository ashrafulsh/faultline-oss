package dev.faultline.inventory.adapter.in.web;

import dev.faultline.inventory.domain.Endpoint;
import dev.faultline.inventory.domain.Kind;
import dev.faultline.inventory.domain.Lifecycle;
import dev.faultline.inventory.domain.Plan;
import dev.faultline.inventory.domain.Role;
import dev.faultline.platform.web.Problems;
import dev.faultline.platform.web.Problems.FieldError;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import tools.jackson.databind.JsonNode;

final class ResourceFields {

  private static final Pattern ID =
      Pattern.compile("\\p{XDigit}{8}(-\\p{XDigit}{4}){3}-\\p{XDigit}{12}");

  private final JsonNode body;

  ResourceFields(@Nullable JsonNode body) {
    if (body == null || !body.isObject()) {
      throw Problems.invalid("", "the body must be an object");
    }
    this.body = body;
  }

  Plan made() {
    return changed(
        new Plan(
            one(Kind.class, "kind"),
            one(Role.class, "role"),
            null,
            Lifecycle.PLANNED,
            null,
            null,
            null,
            null,
            Map.of()));
  }

  Plan change(Plan before) {
    for (String field : List.of("kind", "role")) {
      if (body.has(field)) {
        throw Problems.refusal(
            HttpStatus.UNPROCESSABLE_CONTENT,
            "validation",
            "The kind and the role of a resource never change.",
            List.of(new FieldError("/" + field, "never changes; make a new resource")));
      }
    }
    return changed(before);
  }

  private Plan changed(Plan before) {
    return new Plan(
        before.kind(),
        before.role(),
        text("name", before.name()),
        lifecycle(before.lifecycle()),
        text("vendor", before.vendor()),
        text("model", before.model()),
        text("serial", before.serial()),
        management(before.management()),
        planned(before.planned()));
  }

  Optional<UUID> parent() {
    if (!body.has("parentId")) {
      return Optional.empty();
    }
    String id = body.get("parentId").asString("");
    return Optional.of(idOf(id, "/parentId"));
  }

  static UUID idOf(String text, String pointer) {
    if (!ID.matcher(text).matches()) {
      throw Problems.invalid(pointer, "must be the id of a resource");
    }
    return UUID.fromString(text);
  }

  private <E extends Enum<E>> @Nullable E one(Class<E> type, String field) {
    String word = text(field, null);
    return word == null ? null : oneOf(type, "/" + field, word);
  }

  static <E extends Enum<E>> E oneOf(Class<E> type, String pointer, String word) {
    return Arrays.stream(type.getEnumConstants())
        .filter(value -> value.name().equals(word))
        .findFirst()
        .orElseThrow(() -> Problems.invalid(pointer, "must be one of the values in the list"));
  }

  private @Nullable Lifecycle lifecycle(@Nullable Lifecycle before) {
    String word = text("lifecycle", before == null ? null : before.word());
    return word == null ? null : Lifecycle.of(word).orElse(null);
  }

  private @Nullable Endpoint management(@Nullable Endpoint before) {
    JsonNode wanted = body.get("management");
    if (wanted == null) {
      return before;
    }
    if (wanted.isNull()) {
      return null;
    }
    if (!wanted.isObject()) {
      throw Problems.invalid("/management", "management must be an object");
    }
    JsonNode port = wanted.path("port");
    if (!port.isMissingNode() && !port.canConvertToInt() || port.isNull()) {
      throw Problems.invalid("/management/port", "must be between 1 and 65535");
    }
    return Endpoint.of(
        text(wanted.path("address"), "/management/address"),
        port.isMissingNode() ? null : port.intValue());
  }

  private Map<String, Object> planned(Map<String, Object> before) {
    JsonNode wanted = body.get("planned");
    if (wanted == null) {
      return before;
    }
    if (!wanted.isObject()) {
      throw Problems.invalid("/planned", "planned must be an object");
    }
    Map<String, Object> values = new LinkedHashMap<>();
    wanted.forEachEntry((key, value) -> values.put(key, value(value)));
    return values;
  }

  private static @Nullable Object value(JsonNode value) {
    if (value.isString()) {
      return value.asString();
    }
    if (value.isBoolean()) {
      return value.booleanValue();
    }
    if (value.isIntegralNumber() && value.canConvertToInt()) {
      return value.intValue();
    }
    return value.isIntegralNumber() && value.canConvertToLong() ? value.longValue() : null;
  }

  private @Nullable String text(String field, @Nullable String before) {
    JsonNode wanted = body.get(field);
    return wanted == null ? before : text(wanted, "/" + field);
  }

  private static @Nullable String text(JsonNode value, String pointer) {
    if (value.isNull() || value.isMissingNode()) {
      return null;
    }
    if (!value.isString()) {
      throw Problems.invalid(pointer, "must be a text");
    }
    return value.asString();
  }
}
