package dev.faultline.inventory.application;

import dev.faultline.platform.tenancy.TenantContext;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional
public class Tombstones {

  private static final Duration REMEMBERED = Duration.ofDays(7);

  private final ResourceStore store;
  private final InventoryNews news;

  Tombstones(ResourceStore store, InventoryNews news) {
    this.store = store;
    this.news = news;
  }

  public int write(Instant now, int most) {
    UUID tenant = TenantContext.current().orElseThrow();
    List<UUID> buried = store.bury(now.minus(REMEMBERED), now, most);
    if (!buried.isEmpty()) {
      news.forgotten(tenant, buried, now);
    }
    return buried.size();
  }
}
