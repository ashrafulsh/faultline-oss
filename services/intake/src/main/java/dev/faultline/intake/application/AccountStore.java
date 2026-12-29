package dev.faultline.intake.application;

import dev.faultline.intake.domain.AccountMinute;
import dev.faultline.intake.domain.Loss;
import dev.faultline.intake.domain.SocketLoss;
import java.time.Instant;
import java.util.Collection;
import java.util.Map;
import java.util.UUID;

public interface AccountStore {

  record Entry(
      UUID run,
      Instant at,
      Instant safeUntil,
      Collection<AccountMinute> minutes,
      Collection<Loss> losses,
      Map<String, SpoolPosition> positions,
      Collection<SocketLoss> socketLosses) {}

  void add(Entry entry);

  void removeBefore(Instant oldest);
}
