package dev.faultline.intake.adapter.in.web;

import dev.faultline.intake.adapter.in.web.generated.AccountingApi;
import dev.faultline.intake.adapter.in.web.generated.AccountingMinute;
import dev.faultline.intake.adapter.in.web.generated.LossRecord;
import dev.faultline.intake.adapter.in.web.generated.SilentSource;
import dev.faultline.intake.adapter.in.web.generated.SourceStatus;
import dev.faultline.intake.adapter.in.web.generated.SpoolUse;
import dev.faultline.intake.adapter.in.web.generated.UnownedMessages;
import dev.faultline.intake.adapter.in.web.generated.UnownedMinute;
import dev.faultline.intake.application.AccountBook;
import dev.faultline.intake.application.AccountBook.Line;
import dev.faultline.intake.application.AccountBook.Lost;
import dev.faultline.intake.application.SourceStates;
import dev.faultline.intake.application.SpoolGauge;
import dev.faultline.intake.domain.SourceState;
import dev.faultline.platform.identity.Permission;
import dev.faultline.platform.identity.PlatformEndpoint;
import dev.faultline.platform.identity.RequiresPermission;
import dev.faultline.platform.web.Problems;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RestController;

@RestController
class AccountingController implements AccountingApi {

  private static final Duration LONGEST = Duration.ofDays(1);
  private static final Instant LATEST = Instant.parse("9999-12-31T00:00:00Z");

  private final AccountBook book;
  private final SourceStates states;
  private final SpoolGauge spool;

  AccountingController(AccountBook book, SourceStates states, SpoolGauge spool) {
    this.spool = spool;
    this.book = book;
    this.states = states;
  }

  @Override
  @RequiresPermission(Permission.ALARM_READ)
  public ResponseEntity<List<AccountingMinute>> listAccounting(
      Instant from, Instant to, @Nullable UUID sourceId) {
    checkRange(from, to);
    return ResponseEntity.ok(
        book.perMinute(from, to, sourceId).stream().map(AccountingController::shown).toList());
  }

  @Override
  @RequiresPermission(Permission.ALARM_READ)
  public ResponseEntity<List<LossRecord>> listLosses(Instant from, Instant to) {
    checkRange(from, to);
    return ResponseEntity.ok(
        book.losses(from, to).stream().map(AccountingController::shown).toList());
  }

  @Override
  @RequiresPermission(Permission.ALARM_READ)
  public ResponseEntity<SourceStatus> getSourceStatus(UUID id) {
    SourceState state = states.of(id);
    return ResponseEntity.ok(
        new SourceStatus(
            state.source(),
            SourceStatus.StateEnum.valueOf(state.state().name()),
            state.since(),
            state.lastSeenAt()));
  }

  @Override
  @RequiresPermission(Permission.ALARM_READ)
  public ResponseEntity<List<SilentSource>> listSilentSources() {
    return ResponseEntity.ok(
        states.silent().stream()
            .map(
                one ->
                    new SilentSource(
                        one.source(), one.name(), one.element(), one.since(), one.lastSeenAt()))
            .toList());
  }

  @Override
  @PlatformEndpoint
  @RequiresPermission(Permission.QUARANTINE_MANAGE)
  public ResponseEntity<UnownedMessages> listUnownedMessages(Instant from, Instant to) {
    checkRange(from, to);
    SpoolGauge.Use use = spool.use();
    return ResponseEntity.ok(
        new UnownedMessages(
            new SpoolUse(use.bytes(), use.mostBytes(), use.lanes()),
            book.unowned(from, to).stream()
                .map(
                    one ->
                        new UnownedMinute(
                            one.minute(),
                            one.unregistered(),
                            one.damaged(),
                            one.droppedByTheSystem()))
                .toList()));
  }

  private static void checkRange(Instant from, Instant to) {
    if (from.isBefore(Instant.EPOCH) || from.isAfter(LATEST)) {
      Problems.refuse(Map.of("from", "must be between the years 1970 and 9999"));
    }
    if (!from.isBefore(to) || from.plus(LONGEST).isBefore(to)) {
      Problems.refuse(Map.of("to", "must be after from, by one day at most"));
    }
  }

  private static LossRecord shown(Lost lost) {
    return new LossRecord(
        lost.id(),
        lost.source(),
        lost.sourceName(),
        LossRecord.ReasonEnum.valueOf(lost.reason().name()),
        lost.from(),
        lost.to(),
        lost.count());
  }

  private static AccountingMinute shown(Line line) {
    return new AccountingMinute(
        line.minute(),
        line.received(),
        line.published(),
        line.folded(),
        line.spooled(),
        line.rejected(),
        line.dropped(),
        line.gap());
  }
}
