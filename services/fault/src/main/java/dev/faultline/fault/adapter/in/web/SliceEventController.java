package dev.faultline.fault.adapter.in.web;

import dev.faultline.fault.adapter.in.web.generated.SliceEventItem;
import dev.faultline.fault.adapter.in.web.generated.SliceEventPage;
import dev.faultline.fault.adapter.in.web.generated.SliceEventsApi;
import dev.faultline.fault.application.SliceEvents;
import dev.faultline.platform.identity.Permission;
import dev.faultline.platform.identity.RequiresPermission;
import dev.faultline.platform.web.Problems;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RestController;

@RestController
class SliceEventController implements SliceEventsApi {

  private static final int MOST = 200;

  private final SliceEvents events;

  SliceEventController(SliceEvents events) {
    this.events = events;
  }

  @Override
  @RequiresPermission(Permission.ALARM_READ)
  public ResponseEntity<SliceEventPage> listSliceEvents(Integer limit) {
    if (limit < 1 || limit > MOST) {
      throw Problems.invalid("/limit", "limit must be between 1 and " + MOST);
    }
    return ResponseEntity.ok(
        new SliceEventPage(
            events.newest(limit).stream()
                .map(event -> new SliceEventItem(event.id(), event.receivedAt(), event.body()))
                .toList(),
            null));
  }
}
