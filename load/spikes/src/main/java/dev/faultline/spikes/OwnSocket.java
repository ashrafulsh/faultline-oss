package dev.faultline.spikes;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.locks.LockSupport;

final class OwnSocket {

  record State(long waitingBytes, long drops) {}

  private final String port;
  private final long opened = System.nanoTime();
  private volatile long mostWaitingBytes;
  private volatile long mostWaitingAfterMillis;
  private volatile long firstDropAfterMillis = -1;
  private volatile long lastDropAfterMillis = -1;

  OwnSocket(int port) {
    this.port = ":%04X".formatted(port);
  }

  void watch() {
    Thread.ofPlatform().daemon().start(this::keepLooking);
  }

  long mostWaitingBytes() {
    return mostWaitingBytes;
  }

  long mostWaitingAfterMillis() {
    return mostWaitingAfterMillis;
  }

  long firstDropAfterMillis() {
    return firstDropAfterMillis;
  }

  long lastDropAfterMillis() {
    return lastDropAfterMillis;
  }

  State now() {
    long waiting = 0;
    long drops = 0;
    boolean found = false;
    for (String table : List.of("/proc/net/udp", "/proc/net/udp6")) {
      for (String line : lines(table)) {
        String[] columns = line.trim().split("\\s+");
        if (columns[1].endsWith(port)) {
          found = true;
          waiting += Long.parseLong(columns[4].substring(columns[4].indexOf(':') + 1), 16);
          drops += Long.parseLong(columns[columns.length - 1]);
        }
      }
    }
    if (!found) {
      throw new IllegalStateException("no socket on port " + port + " in /proc/net/udp or udp6");
    }
    return new State(waiting, drops);
  }

  private void keepLooking() {
    long drops = 0;
    while (true) {
      State state = now();
      if (state.waitingBytes() > mostWaitingBytes) {
        mostWaitingBytes = state.waitingBytes();
        mostWaitingAfterMillis = millisSinceOpened();
      }
      if (state.drops() > drops) {
        drops = state.drops();
        lastDropAfterMillis = millisSinceOpened();
        if (firstDropAfterMillis < 0) {
          firstDropAfterMillis = lastDropAfterMillis;
        }
      }
      LockSupport.parkNanos(20_000_000);
    }
  }

  private long millisSinceOpened() {
    return (System.nanoTime() - opened) / 1_000_000;
  }

  private static List<String> lines(String table) {
    try {
      return Files.readAllLines(Path.of(table));
    } catch (IOException unreadable) {
      throw new UncheckedIOException(unreadable);
    }
  }
}
