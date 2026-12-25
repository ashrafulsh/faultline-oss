package dev.faultline.inventory.domain;

import static dev.faultline.inventory.domain.Kind.FIBRE;
import static dev.faultline.inventory.domain.Kind.MANAGED_ELEMENT;
import static dev.faultline.inventory.domain.Kind.OPTICAL_PATH;
import static dev.faultline.inventory.domain.Kind.PORT;
import static dev.faultline.inventory.domain.Kind.POWER_UNIT;
import static dev.faultline.inventory.domain.Kind.TUNNEL;

public enum RelationType {
  CONNECTS,
  DEPENDS_ON,
  CARRIED_BY,
  POWERED_BY;

  private static final int NO_LIMIT = Integer.MAX_VALUE;

  public boolean joins(Kind from, Kind to) {
    return switch (this) {
      case CONNECTS -> (from == FIBRE || from == PORT) && to == PORT;
      case DEPENDS_ON -> true;
      case CARRIED_BY ->
          (from == OPTICAL_PATH || from == TUNNEL) && (to == FIBRE || to == OPTICAL_PATH);
      case POWERED_BY -> from == MANAGED_ELEMENT && to == POWER_UNIT;
    };
  }

  public int mostFrom(Kind from) {
    return this == POWERED_BY || this == CONNECTS && from == FIBRE ? 2 : NO_LIMIT;
  }
}
