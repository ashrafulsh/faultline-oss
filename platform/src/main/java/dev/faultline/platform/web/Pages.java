package dev.faultline.platform.web;

import dev.faultline.platform.web.Problems.FieldError;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import java.util.function.BiFunction;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;

public record Pages<T>(List<T> items, @Nullable String nextCursor) {

  private static final int MOST = 200;
  private static final int LENGTH_OF_AN_ID = 36;

  public static int oneMoreThan(int limit) {
    if (limit < 1 || limit > MOST) {
      throw Problems.invalid("/limit", "limit must be between 1 and " + MOST);
    }
    return limit + 1;
  }

  public static <T> Pages<T> of(List<T> found, int limit, Function<T, String> place) {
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

  public static <T> T after(@Nullable String cursor, T start, Function<String, T> read) {
    if (cursor == null) {
      return start;
    }
    try {
      return read.apply(new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8));
    } catch (IllegalArgumentException | IndexOutOfBoundsException unreadable) {
      throw unusable("/cursor", "cursor must be the nextCursor of the page before");
    }
  }

  public static String placeOf(String name, UUID id) {
    return id + name;
  }

  public static <T> T position(String place, BiFunction<String, UUID, T> read) {
    return read.apply(
        place.substring(LENGTH_OF_AN_ID), UUID.fromString(place.substring(0, LENGTH_OF_AN_ID)));
  }

  public static RuntimeException unusable(String pointer, String detail) {
    return Problems.refusal(
        HttpStatus.UNPROCESSABLE_CONTENT,
        "validation",
        detail,
        List.of(new FieldError(pointer, detail)));
  }
}
