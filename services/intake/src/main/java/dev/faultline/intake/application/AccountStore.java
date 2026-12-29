package dev.faultline.intake.application;

import dev.faultline.intake.domain.AccountMinute;
import dev.faultline.intake.domain.Loss;
import java.time.Instant;
import java.util.Collection;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

public interface AccountStore {

  record Entry(
      UUID run,
      Instant at,
      Instant safeUntil,
      Collection<AccountMinute> minutes,
      Collection<Loss> losses,
      @Nullable SpoolPosition position) {}

  void add(Entry entry);

  void removeBefore(Instant oldest);
}
