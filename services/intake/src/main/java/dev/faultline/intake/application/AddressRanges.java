package dev.faultline.intake.application;

import dev.faultline.intake.domain.AddressRange;
import dev.faultline.platform.audit.Audit;
import dev.faultline.platform.tenancy.TenantContext;
import dev.faultline.platform.tenancy.TenantDirectory;
import dev.faultline.platform.web.Problems;
import dev.faultline.platform.web.Versions;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
@Transactional
public class AddressRanges {

  private final RangeStore store;
  private final TenantDirectory tenants;
  private final Audit audit;
  private final ApplicationEventPublisher events;

  AddressRanges(
      RangeStore store, TenantDirectory tenants, Audit audit, ApplicationEventPublisher events) {
    this.store = store;
    this.tenants = tenants;
    this.audit = audit;
    this.events = events;
  }

  record Seen(List<String> ranges) {

    static Seen of(List<AddressRange> ranges) {
      return new Seen(ranges.stream().map(AddressRange::toString).toList());
    }
  }

  @Transactional(readOnly = true)
  public List<AddressRange> ofThisTenant() {
    knownTenant();
    return store.all();
  }

  public List<AddressRange> replace(int tag, List<String> texts) {
    UUID tenant = knownTenant();
    List<AddressRange> wanted = read(texts);
    store.lock(tenant);
    List<AddressRange> before = store.all();
    if (AddressRange.tag(before) != tag) {
      throw Versions.changedMeanwhile();
    }
    if (!Set.copyOf(wanted).equals(Set.copyOf(before))) {
      store.replace(tenant, wanted);
      audit.record(
          "tenant.address-ranges-set",
          "tenant",
          tenant.toString(),
          Seen.of(before),
          Seen.of(wanted),
          null);
      events.publishEvent(new RegistryChanged());
    }
    return store.all();
  }

  private UUID knownTenant() {
    UUID tenant = TenantContext.current().orElseThrow();
    if (tenants.find(tenant).isEmpty()) {
      throw Problems.refusal(
          HttpStatus.NOT_FOUND, "tenant-not-found", "There is no operator with this id.");
    }
    return tenant;
  }

  private static List<AddressRange> read(List<String> texts) {
    Map<String, String> faults = new LinkedHashMap<>();
    if (texts.size() > AddressRange.MOST) {
      faults.put("ranges", "at most " + AddressRange.MOST + " ranges are possible");
      Problems.refuse(faults);
    }
    List<AddressRange> ranges = new ArrayList<>(texts.size());
    for (int number = 0; number < texts.size(); number++) {
      Optional<AddressRange> range =
          Optional.ofNullable(texts.get(number)).flatMap(AddressRange::of);
      if (range.isEmpty()) {
        faults.put(
            "ranges/" + number,
            "must be the first address of a range and its bits, such as 10.211.7.0/25");
      } else if (ranges.stream().anyMatch(range.get()::overlaps)) {
        faults.put("ranges/" + number, "overlaps with a range before it");
      }
      range.ifPresent(ranges::add);
    }
    Problems.refuse(faults);
    return ranges;
  }
}
