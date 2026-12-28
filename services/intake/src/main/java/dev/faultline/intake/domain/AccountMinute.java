package dev.faultline.intake.domain;

import java.time.Instant;
import java.util.UUID;

public record AccountMinute(
    UUID tenant,
    UUID source,
    Instant minute,
    long received,
    long published,
    long folded,
    long spooled,
    long rejected,
    long dropped) {

  public AccountMinute plus(AccountMinute other) {
    return new AccountMinute(
        tenant,
        source,
        minute,
        received + other.received,
        published + other.published,
        folded + other.folded,
        spooled + other.spooled,
        rejected + other.rejected,
        dropped + other.dropped);
  }

  public long open() {
    return received - published - folded - spooled - rejected - dropped;
  }
}
