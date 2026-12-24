package dev.faultline.platform.identity;

import dev.faultline.platform.tenancy.TenantContext;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
class ProbeController {

  record Seen(@Nullable UUID tenant) {}

  record Note(int number) {}

  @SignedInIsEnough
  @GetMapping("/probe/anybody")
  Seen anybody() {
    return seen();
  }

  @RequiresPermission(Permission.ALARM_ACK)
  @PostMapping("/probe/acknowledge")
  Seen acknowledge(@RequestBody Note note) {
    return seen();
  }

  @RequiresPermission(Permission.TICKET_CLOSE)
  @GetMapping("/probe/every-ticket")
  Seen everyTicket() {
    return seen();
  }

  @RequiresPermission(value = Permission.TICKET_CLOSE, narrowed = true)
  @GetMapping("/probe/own-ticket")
  Seen ownTicket() {
    return seen();
  }

  @PlatformEndpoint
  @RequiresPermission(Permission.AUDIT_READ)
  @GetMapping("/probe/platform")
  Seen platform() {
    return seen();
  }

  @PlatformEndpoint
  @SignedInIsEnough
  @GetMapping("/probe/platform-page")
  Seen platformPage() {
    return seen();
  }

  @RequiresPermission(Permission.AUDIT_READ)
  @GetMapping("/probe/audit")
  Seen audit() {
    return seen();
  }

  private static Seen seen() {
    return new Seen(TenantContext.current().orElse(null));
  }
}
