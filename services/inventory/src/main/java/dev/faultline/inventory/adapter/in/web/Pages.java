package dev.faultline.inventory.adapter.in.web;

import dev.faultline.inventory.application.ResourceStore.Position;
import dev.faultline.inventory.domain.Plan;
import dev.faultline.inventory.domain.ServicePlan;
import dev.faultline.platform.web.Problems;
import dev.faultline.platform.web.Problems.FieldError;
import java.nio.charset.StandardCharsets;
import java.time.DateTimeException;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;

record Pages<T>(List<T> items, @Nullable String nextCursor) {

  private static final int MOST = 200;
  private static final int LENGTH_OF_AN_ID = 36;
  private static final Instant EARLIEST = Instant.EPOCH;
  private static final Instant LATEST = Instant.parse("9999-01-01T00:00:00Z");

  static int oneMoreThan(int limit) {
    if (limit < 1 || limit > MOST) {
      throw Problems.invalid("/limit", "limit must be between 1 and " + MOST);
    }
    return limit + 1;
  }

  static <T> Pages<T> of(List<T> found, int limit, Function<T, String> place) {
    if (found.size() <= limit) {
      return new Pages<>(found, null);
    }
    List<T> page = found.subList(0, limit);
    String next = place.apply(page.getLast());
    return new Pages<>(
        page,
        Base64.getUrlEncoder()
            .withoutPadding()
            .encodeToString(next.getBytes(StandardCharsets.UTF_8)));
  }

  static <T> T after(@Nullable String cursor, T start, Function<String, T> read) {
    if (cursor == null) {
      return start;
    }
    try {
      return read.apply(new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8));
    } catch (IllegalArgumentException | IndexOutOfBoundsException unreadable) {
      throw unusable("/cursor", "cursor must be the nextCursor of the page before");
    }
  }

  static String placeOf(String name, UUID id) {
    return id + name;
  }

  static Position position(String place) {
    String name = place.substring(LENGTH_OF_AN_ID);
    if (!Plan.isName(name) && !ServicePlan.isName(name)) {
      throw new IllegalArgumentException();
    }
    return new Position(name, UUID.fromString(place.substring(0, LENGTH_OF_AN_ID)));
  }

  static @Nullable Instant moment(@Nullable String asOf) {
    if (asOf == null) {
      return null;
    }
    try {
      Instant moment = Instant.parse(asOf);
      return moment.isBefore(EARLIEST) ? EARLIEST : moment.isAfter(LATEST) ? LATEST : moment;
    } catch (DateTimeException unreadable) {
      throw unusable("/asOf", "asOf must be a time such as 2027-01-05T10:00:00Z");
    }
  }

  private static RuntimeException unusable(String pointer, String detail) {
    return Problems.refusal(
        HttpStatus.UNPROCESSABLE_CONTENT,
        "validation",
        detail,
        List.of(new FieldError(pointer, detail)));
  }
}
