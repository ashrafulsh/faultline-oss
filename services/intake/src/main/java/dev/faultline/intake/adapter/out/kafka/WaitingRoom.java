package dev.faultline.intake.adapter.out.kafka;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.concurrent.TimeUnit;
import org.jspecify.annotations.Nullable;

final class WaitingRoom<T> {

  static final long MOST_BYTES = 64L * 1024 * 1024;
  static final int AROUND_ONE = 256;

  private static final long NEARLY_FULL = MOST_BYTES / 10 * 8;

  private record Seat<T>(T guest, int bytes) {}

  private final Deque<Seat<T>> seats = new ArrayDeque<>();
  private long bytes;
  private boolean closed;

  synchronized boolean offer(T guest, int size) {
    int taken = size + AROUND_ONE;
    if (closed || bytes + taken > MOST_BYTES) {
      return false;
    }
    bytes += taken;
    seats.addLast(new Seat<>(guest, taken));
    notifyAll();
    return true;
  }

  synchronized @Nullable T next(long millis) {
    long end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(millis);
    try {
      long left = millis;
      while (seats.isEmpty() && !closed && left > 0) {
        wait(left);
        left = TimeUnit.NANOSECONDS.toMillis(end - System.nanoTime());
      }
    } catch (InterruptedException hurried) {
      Thread.currentThread().interrupt();
      return null;
    }
    Seat<T> seat = seats.pollFirst();
    if (seat == null) {
      return null;
    }
    bytes -= seat.bytes();
    return seat.guest();
  }

  synchronized boolean isNearlyFull() {
    return bytes > NEARLY_FULL;
  }

  synchronized boolean isOver() {
    return closed && seats.isEmpty();
  }

  synchronized void open() {
    closed = false;
  }

  synchronized void close() {
    closed = true;
    notifyAll();
  }

  synchronized int size() {
    return seats.size();
  }
}
