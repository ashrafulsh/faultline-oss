package dev.faultline.intake.adapter.in.web;

import dev.faultline.intake.adapter.in.web.generated.QuarantineApi;
import dev.faultline.intake.adapter.in.web.generated.QuarantinedEvent;
import dev.faultline.intake.adapter.in.web.generated.QuarantinedEventPage;
import dev.faultline.intake.adapter.in.web.generated.SourceChannel;
import dev.faultline.intake.application.Quarantine;
import dev.faultline.intake.application.QuarantineShelf.Place;
import dev.faultline.platform.identity.Permission;
import dev.faultline.platform.identity.PlatformEndpoint;
import dev.faultline.platform.identity.RequiresPermission;
import dev.faultline.platform.web.Pages;
import java.time.DateTimeException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RestController;

@RestController
class QuarantineController implements QuarantineApi {

  private static final Place START =
      new Place(Instant.parse("9999-12-31T00:00:00Z"), new UUID(-1, -1));

  private final Quarantine quarantine;

  QuarantineController(Quarantine quarantine) {
    this.quarantine = quarantine;
  }

  @Override
  @PlatformEndpoint
  @RequiresPermission(Permission.QUARANTINE_MANAGE)
  public ResponseEntity<QuarantinedEventPage> listQuarantine(
      Integer limit, @Nullable String cursor) {
    Pages<dev.faultline.intake.domain.QuarantinedEvent> page =
        Pages.of(
            quarantine.newest(
                Pages.after(cursor, START, QuarantineController::place), Pages.oneMoreThan(limit)),
            limit,
            last -> Pages.placeOf(last.receivedAt().toString(), last.id()));
    return ResponseEntity.ok(
        new QuarantinedEventPage(
            page.items().stream().map(QuarantineController::shown).toList(), page.nextCursor()));
  }

  private static Place place(String text) {
    return Pages.position(
        text,
        (moment, id) -> {
          try {
            Instant receivedAt = Instant.parse(moment);
            if (receivedAt.isBefore(Instant.EPOCH) || receivedAt.isAfter(START.receivedAt())) {
              throw new IllegalArgumentException(moment);
            }
            return new Place(receivedAt, id);
          } catch (DateTimeException noMoment) {
            throw new IllegalArgumentException(noMoment);
          }
        });
  }

  private static QuarantinedEvent shown(dev.faultline.intake.domain.QuarantinedEvent event) {
    return new QuarantinedEvent(
        event.id(),
        event.receivedAt(),
        event.address(),
        SourceChannel.valueOf(event.channel().name()),
        event.identity(),
        QuarantinedEvent.ReasonEnum.valueOf(event.reason().name()),
        event.sample() == null ? null : HexFormat.of().formatHex(event.sample()));
  }
}
