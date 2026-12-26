package dev.faultline.inventory.adapter.in.web;

import dev.faultline.inventory.application.ResourceStore.Position;
import dev.faultline.inventory.domain.Plan;
import dev.faultline.inventory.domain.ServicePlan;
import dev.faultline.platform.web.Pages;
import java.time.DateTimeException;
import java.time.Instant;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

final class Places {

  private static final Instant EARLIEST = Instant.EPOCH;
  private static final Instant LATEST = Instant.parse("9999-01-01T00:00:00Z");

  private Places() {}

  static Position position(String place) {
    return Pages.position(place, Places::position);
  }

  private static Position position(String name, UUID id) {
    if (!Plan.isName(name) && !ServicePlan.isName(name)) {
      throw new IllegalArgumentException();
    }
    return new Position(name, id);
  }

  static @Nullable Instant moment(@Nullable String asOf) {
    if (asOf == null) {
      return null;
    }
    try {
      Instant moment = Instant.parse(asOf);
      return moment.isBefore(EARLIEST) ? EARLIEST : moment.isAfter(LATEST) ? LATEST : moment;
    } catch (DateTimeException unreadable) {
      throw Pages.unusable("/asOf", "asOf must be a time such as 2027-01-05T10:00:00Z");
    }
  }
}
