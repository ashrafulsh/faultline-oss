package dev.faultline.intake.adapter.in.web;

import dev.faultline.intake.application.Position;
import dev.faultline.intake.domain.Login;
import dev.faultline.platform.web.Pages;
import org.jspecify.annotations.Nullable;

final class Fields {

  private Fields() {}

  static Position position(String place) {
    return Pages.position(
        place,
        (name, id) -> {
          if (!Login.isName(name)) {
            throw new IllegalArgumentException();
          }
          return new Position(name, id);
        });
  }

  static <T extends Enum<T>> @Nullable T same(Class<T> type, @Nullable Enum<?> other) {
    return other == null ? null : Enum.valueOf(type, other.name());
  }
}
