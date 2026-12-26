package dev.faultline.inventory.adapter.in.web;

import dev.faultline.inventory.domain.Criticality;
import dev.faultline.inventory.domain.ServiceKind;
import dev.faultline.inventory.domain.ServicePlan;
import dev.faultline.inventory.domain.ServiceState;
import dev.faultline.platform.web.Problems;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;

record ServiceFields(JsonNode body) {

  ServiceFields {
    if (!body.isObject()) {
      throw Problems.invalid("", "the body must be an object");
    }
  }

  ServicePlan made() {
    return changed(new ServicePlan(null, null, null, null, ServiceState.DESIGNED, null));
  }

  ServicePlan changed(ServicePlan before) {
    return new ServicePlan(
        text("name", before.name()),
        text("code", before.code()),
        one("kind", before.kind(), word -> ResourceFields.oneOf(ServiceKind.class, "/kind", word)),
        one("criticality", before.criticality(), word -> Criticality.of(word).orElse(null)),
        one("state", before.state(), word -> ServiceState.of(word).orElse(null)),
        text("customerRef", before.customerRef()));
  }

  private <T> @Nullable T one(
      String field, @Nullable T before, Function<String, @Nullable T> read) {
    if (!body.has(field)) {
      return before;
    }
    String word = text(field, null);
    return word == null ? null : read.apply(word);
  }

  private @Nullable String text(String field, @Nullable String before) {
    JsonNode wanted = body.get(field);
    if (wanted == null) {
      return before;
    }
    if (wanted.isNull()) {
      return null;
    }
    if (!wanted.isString()) {
      throw Problems.invalid("/" + field, "must be a text");
    }
    return wanted.asString();
  }
}
