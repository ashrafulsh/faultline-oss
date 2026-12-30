package dev.faultline.intake.application;

import dev.faultline.intake.application.SourceStateStore.Change;
import dev.faultline.intake.application.SourceStateStore.LossSince;
import dev.faultline.intake.domain.SourceState;
import dev.faultline.intake.domain.SourceState.Word;
import dev.faultline.platform.messaging.Event;
import dev.faultline.platform.messaging.Outbox;
import dev.faultline.platform.tenancy.TenantContext;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional
public class SourceStates {

  static final String TOPIC = "intake.source-status.v1";

  private static final int MOST_SILENT = 200;

  private final SourceStateStore store;
  private final Outbox outbox;

  SourceStates(SourceStateStore store, Outbox outbox) {
    this.store = store;
    this.outbox = outbox;
  }

  record Changed(
      UUID sourceId,
      UUID tenantId,
      @Nullable UUID elementId,
      Word state,
      Instant since,
      @Nullable Instant lastSeenAt,
      @Nullable LossSince lossSince) {}

  void change(List<Change> changes, Instant now) {
    UUID tenant = TenantContext.current().orElseThrow();
    Map<UUID, LossSince> losses = store.losses(changes);
    store.store(changes, now);
    outbox.add(
        changes.stream()
            .map(
                change ->
                    new Event(
                        TOPIC,
                        tenant + ":" + change.source(),
                        "source-status",
                        1,
                        now,
                        new Changed(
                            change.source(),
                            tenant,
                            change.element(),
                            change.state(),
                            now,
                            change.lastSeenAt(),
                            losses.get(change.source()))))
            .toList());
  }

  @Transactional(readOnly = true)
  public List<SourceState.Silent> silent() {
    return store.silent(MOST_SILENT);
  }

  @Transactional(readOnly = true)
  public SourceState of(UUID source) {
    return store.find(source).orElseThrow(Sources::notFound);
  }
}
