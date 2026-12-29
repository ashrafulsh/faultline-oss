package dev.faultline.intake;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.locks.LockSupport;

final class Talker {

  private static final int IN_ONE_GO = 20;
  private static final double NANOS = 1e9;

  private final List<Instant> sentAt = Collections.synchronizedList(new ArrayList<>());
  private final String device;
  private final int port;
  private final String host;
  private final int perSecond;
  private final String more;
  private volatile boolean isOver;
  private Thread thread;

  Talker(String device, int port, String host, int perSecond) {
    this(device, port, host, perSecond, 0);
  }

  Talker(String device, int port, String host, int perSecond, int moreBytes) {
    more = " x".repeat(moreBytes / 2);
    this.device = device;
    this.port = port;
    this.host = host;
    this.perSecond = perSecond;
  }

  Talker start() {
    thread = Thread.ofPlatform().name("talker").start(() -> talk(0, Integer.MAX_VALUE));
    return this;
  }

  List<Instant> end() throws InterruptedException {
    isOver = true;
    thread.join();
    return List.copyOf(sentAt);
  }

  void talk(int from, int to) {
    long begun = System.nanoTime();
    try (DatagramSocket socket =
        new DatagramSocket(new InetSocketAddress(InetAddress.getByName(device), 0))) {
      for (int i = from; i < to && !isOver; i++) {
        byte[] line =
            "<187>1 2027-01-01T00:00:00Z %s app - - - %d%s"
                .formatted(host, i, more)
                .getBytes(StandardCharsets.UTF_8);
        sentAt.add(Instant.now());
        socket.send(
            new DatagramPacket(line, line.length, InetAddress.getByName("127.0.0.1"), port));
        if (i % IN_ONE_GO == IN_ONE_GO - 1) {
          LockSupport.parkNanos(
              begun + (long) ((i - from) * NANOS / perSecond) - System.nanoTime());
        }
      }
    } catch (IOException broken) {
      throw new IllegalStateException(broken);
    }
  }
}
