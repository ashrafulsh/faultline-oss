package dev.faultline.intake.application;

import java.net.InetAddress;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class FairRoom {

  static final int MOST_BYTES = 16 * 1024 * 1024;
  static final int AROUND_ONE = 256;

  private static final Logger LOG = LoggerFactory.getLogger(FairRoom.class);
  private static final Duration LONGEST_GOODBYE = Duration.ofSeconds(3);

  private record Seat(int bytes, Runnable work) {}

  private static final class Line {
    private final Deque<Seat> seats = new ArrayDeque<>();
    private int bytes;
  }

  private final Map<InetAddress, Line> lines = new LinkedHashMap<>();
  private final Thread worker;
  private int bytes;
  private long drops;
  private boolean isClosed;
  private boolean isWorking;

  public FairRoom(String name) {
    worker = Thread.ofPlatform().name(name).unstarted(this::work);
  }

  public void open() {
    worker.start();
  }

  public synchronized void offer(InetAddress sender, int size, Runnable work) {
    Line line = lines.get(sender);
    int taken = size + AROUND_ONE;
    int own = line == null ? 0 : line.bytes;
    if (isClosed || own + taken > MOST_BYTES - bytes) {
      drops++;
      return;
    }
    if (line == null) {
      line = new Line();
      lines.put(sender, line);
    }
    line.seats.addLast(new Seat(taken, work));
    line.bytes += taken;
    bytes += taken;
    notifyAll();
  }

  public synchronized boolean isEmpty() {
    return lines.isEmpty() && !isWorking;
  }

  public synchronized long drops() {
    return drops;
  }

  public void close() {
    synchronized (this) {
      isClosed = true;
      notifyAll();
    }
    try {
      if (!worker.join(LONGEST_GOODBYE)) {
        LOG.warn("messages of {} senders were not read before the end", senders());
      }
    } catch (InterruptedException hurried) {
      Thread.currentThread().interrupt();
    }
  }

  private synchronized int senders() {
    return lines.size();
  }

  private void work() {
    for (Runnable next = next(); next != null; next = next()) {
      try {
        next.run();
      } catch (RuntimeException failure) {
        LOG.warn("a message could not be read", failure);
      }
    }
  }

  private synchronized @Nullable Runnable next() {
    isWorking = false;
    try {
      while (lines.isEmpty() && !isClosed) {
        wait();
      }
    } catch (InterruptedException hurried) {
      Thread.currentThread().interrupt();
      return null;
    }
    Iterator<Map.Entry<InetAddress, Line>> all = lines.entrySet().iterator();
    if (!all.hasNext()) {
      return null;
    }
    Map.Entry<InetAddress, Line> first = all.next();
    InetAddress sender = first.getKey();
    Line line = first.getValue();
    all.remove();
    isWorking = true;
    Seat seat = line.seats.removeFirst();
    line.bytes -= seat.bytes();
    bytes -= seat.bytes();
    if (!line.seats.isEmpty()) {
      lines.put(sender, line);
    }
    return seat.work();
  }
}
