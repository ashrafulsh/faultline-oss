package dev.faultline.inventory.domain;

import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.UUID;

public record Place(String dn, UUID parentId, UUID siteId, UUID elementId) {

  public enum Fault {
    CONTAINMENT_CYCLE,
    INVALID_PARENT
  }

  private static final String BELOW = "/";
  private static final int LONGEST_DN = 2_000;

  public static Place of(UUID id, Plan plan, Resource parent) {
    String own = ownPart(plan);
    if (parent == null) {
      return new Place(own, null, null, null);
    }
    Place outer = parent.place();
    return new Place(
        outer.dn() + BELOW + own,
        parent.id(),
        plan.kind() == Kind.SITE ? id : outer.siteId(),
        plan.kind() == Kind.MANAGED_ELEMENT ? id : outer.elementId());
  }

  public Place renamed(Plan plan) {
    String outer = dn.substring(0, dn.lastIndexOf(BELOW) + 1);
    return new Place(outer + ownPart(plan), parentId, siteId, elementId);
  }

  private static String ownPart(Plan plan) {
    return plan.kind().inNames() + "=" + plan.name();
  }

  public static Optional<Fault> fault(Plan plan, Place before, Resource parent) {
    if (before != null && parent != null && before.holds(parent.place())) {
      return Optional.of(Fault.CONTAINMENT_CYCLE);
    }
    boolean isAllowed =
        parent == null
            ? plan.kind().standsAlone()
            : plan.kind().mayStandIn(parent.plan().kind(), parent.plan().role());
    return isAllowed ? Optional.empty() : Optional.of(Fault.INVALID_PARENT);
  }

  public boolean isTooLong() {
    return dn.getBytes(StandardCharsets.UTF_8).length > LONGEST_DN;
  }

  private boolean holds(Place other) {
    return other.dn.equals(dn) || other.dn.startsWith(dn + BELOW);
  }
}
