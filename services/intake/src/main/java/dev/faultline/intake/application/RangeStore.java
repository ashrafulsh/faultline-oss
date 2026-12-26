package dev.faultline.intake.application;

import dev.faultline.intake.domain.AddressRange;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

public interface RangeStore {

  void lock(UUID tenant);

  List<AddressRange> all();

  void replace(UUID tenant, Collection<AddressRange> ranges);
}
