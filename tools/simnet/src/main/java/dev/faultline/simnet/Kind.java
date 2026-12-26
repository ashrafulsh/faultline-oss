package dev.faultline.simnet;

enum Kind {
  RAISE,
  CLEAR,
  COLD_START,
  LINK_DOWN,
  LINK_UP,
  MUTE,
  UNMUTE,
  SYSLOG,
  VES,
  PM_FILE,
  LOAD,
  COUNTER_WRAP,
  COUNTER_RESET;

  Kind end() {
    return switch (this) {
      case RAISE -> CLEAR;
      case LINK_DOWN -> LINK_UP;
      case VES -> VES;
      default -> throw new IllegalArgumentException(this + " has no end, so no clearAfter");
    };
  }
}
