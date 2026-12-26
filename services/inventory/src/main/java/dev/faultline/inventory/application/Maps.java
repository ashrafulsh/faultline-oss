package dev.faultline.inventory.application;

import dev.faultline.inventory.domain.MapLayout;
import dev.faultline.inventory.domain.RegionMap;
import dev.faultline.inventory.domain.RegionMap.Level;
import dev.faultline.inventory.domain.RegionMap.Link;
import dev.faultline.inventory.domain.RegionMap.Spot;
import dev.faultline.platform.tenancy.TenantContext;
import dev.faultline.platform.web.Problems;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
@Transactional
public class Maps {

  static final int MOST_ELEMENTS = 800;
  private static final int MOST_SITES = 2_000;

  private final MapStore store;

  Maps(MapStore store) {
    this.store = store;
  }

  public RegionMap of(String region, Level wanted) {
    UUID id =
        store
            .region(region)
            .orElseThrow(
                () ->
                    Problems.refusal(
                        HttpStatus.NOT_FOUND,
                        "region-not-found",
                        "There is no region with this name."));
    Level level = wanted;
    List<Spot> found = List.of();
    if (level == Level.ELEMENT) {
      found = store.spots(id, level, MOST_ELEMENTS + 1);
    }
    boolean isGrouped = found.size() > MOST_ELEMENTS;
    if (isGrouped || level == Level.SITE) {
      level = Level.SITE;
      found = store.spots(id, level, MOST_SITES);
    }
    Set<UUID> shown = found.stream().map(Spot::id).collect(Collectors.toSet());
    List<Link> links =
        shown.isEmpty()
            ? List.of()
            : store.links(id, level).stream()
                .filter(link -> shown.contains(link.from()) && shown.contains(link.to()))
                .toList();
    List<Spot> placed = MapLayout.placed(found, links);
    List<Spot> fresh = MapLayout.toKeep(found, placed, links);
    if (!fresh.isEmpty()) {
      store.keep(TenantContext.current().orElseThrow(), id, level, fresh);
      placed = MapLayout.placed(store.spots(id, level, MOST_SITES), links);
    }
    return new RegionMap(id, region, level, isGrouped, placed, links);
  }
}
