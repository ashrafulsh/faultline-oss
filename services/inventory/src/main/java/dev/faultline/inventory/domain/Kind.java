package dev.faultline.inventory.domain;

import java.util.Set;

public enum Kind {
  REGION("Region"),
  SITE("Site", REGION),
  RACK("Rack", SITE),
  POWER_UNIT("PowerUnit", SITE, RACK),
  MANAGED_ELEMENT("ManagedElement", SITE, RACK),
  CARD("Card", MANAGED_ELEMENT),
  PORT("Port", CARD, MANAGED_ELEMENT),
  INTERFACE("Interface", PORT, MANAGED_ELEMENT),
  CELL("Cell", MANAGED_ELEMENT),
  FIBRE("Fibre"),
  OPTICAL_PATH("OpticalPath"),
  TUNNEL("Tunnel");

  private final String inNames;
  private final Set<Kind> parents;

  Kind(String inNames, Kind... parents) {
    this.inNames = inNames;
    this.parents = Set.of(parents);
  }

  public String inNames() {
    return inNames;
  }

  public boolean isPlace() {
    return this == REGION || this == SITE;
  }

  boolean standsAlone() {
    return parents.isEmpty();
  }

  boolean mayStandIn(Kind parent, Role role) {
    return parents.contains(parent) && (this != CELL || role == Role.GNODEB);
  }
}
