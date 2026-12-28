package dev.faultline.intake.application;

import dev.faultline.intake.domain.AccountMinute;
import java.time.Instant;
import java.util.Collection;

public interface AccountStore {

  void add(Collection<AccountMinute> minutes);

  void removeBefore(Instant oldest);
}
