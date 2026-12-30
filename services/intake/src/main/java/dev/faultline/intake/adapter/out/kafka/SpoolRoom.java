package dev.faultline.intake.adapter.out.kafka;

import org.jspecify.annotations.Nullable;

final class SpoolRoom {

  private final long most;
  private final @Nullable SpoolRoom around;
  private long used;

  SpoolRoom(long most, @Nullable SpoolRoom around) {
    this.most = most;
    this.around = around;
  }

  synchronized boolean take(long bytes) {
    if (used + bytes > most || around != null && !around.take(bytes)) {
      return false;
    }
    used += bytes;
    return true;
  }

  synchronized void holdsAlready(long bytes) {
    used += bytes;
    if (around != null) {
      around.holdsAlready(bytes);
    }
  }

  void giveBack(long bytes) {
    holdsAlready(-bytes);
  }

  synchronized long used() {
    return used;
  }
}
