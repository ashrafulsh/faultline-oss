package dev.faultline.inventory.application;

import dev.faultline.inventory.domain.RegionMap.Level;
import dev.faultline.inventory.domain.RegionMap.Link;
import dev.faultline.inventory.domain.RegionMap.Spot;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface MapStore {

  Optional<UUID> region(String name);

  List<Spot> spots(UUID region, Level level, int most);

  List<Link> links(UUID region, Level level);

  void keep(UUID tenant, UUID region, Level level, List<Spot> placed);
}
