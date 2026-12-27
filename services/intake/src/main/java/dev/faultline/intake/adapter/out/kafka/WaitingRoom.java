package dev.faultline.intake.adapter.out.kafka;

import java.util.ArrayDeque;
import java.util.Deque;
import org.jspecify.annotations.Nullable;

final class WaitingRoom<T> {

  static final long MOST_BYTES = 64L * 1024 * 1024;
  static final int AROUND_ONE = 256;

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

  synchronized @Nullable T next() {
    try {
      while (seats.isEmpty() && !closed) {
        wait();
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
