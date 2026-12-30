package dev.faultline.trapgen;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.Locale;
import java.util.concurrent.locks.LockSupport;

public final class Trapgen {

  private static final Duration QUIET = Duration.ofSeconds(2);

  private Trapgen() {}

  public static void main(String[] arguments) throws IOException {
    switch (arguments[0]) {
      case "sink" -> sink(Integer.parseInt(arguments[1]));
      case "send" ->
          send(
              new InetSocketAddress(
                  InetAddress.getByName(arguments[1]), Integer.parseInt(arguments[2])),
              Integer.parseInt(arguments[3]),
              Integer.parseInt(arguments[4]));
      default ->
          throw new IllegalArgumentException(
              "sink <port> | send <host> <port> <per second> <seconds>");
    }
  }

  private static void sink(int port) throws IOException {
    try (Sink sink = new Sink(port)) {
      System.out.println("listening");
      long received = sink.countUntilQuiet(QUIET);
      System.out.printf("{\"received\":%d,\"droppedByTheSystem\":%d}%n", received, sink.dropped());
    }
  }

  private static void send(InetSocketAddress to, int perSecond, int seconds) throws IOException {
    Schedule schedule = run(to, perSecond, (long) perSecond * seconds);
    System.out.printf(
        Locale.ROOT,
        "{\"wanted\":%d,\"sent\":%d,\"achieved\":%d,\"lateShare\":%.4f,\"kept\":%b}%n",
        perSecond,
        schedule.sent(),
        schedule.achieved(),
        schedule.lateShare(),
        schedule.isKept());
  }

  static Schedule run(InetSocketAddress to, int perSecond, long count) throws IOException {
    Schedule schedule = new Schedule(perSecond);
    Traps traps = new Traps("invented", perSecond);
    try (DatagramSocket socket = new DatagramSocket()) {
      long begun = System.nanoTime();
      for (long number = 0; number < count; number++) {
        byte[] trap = traps.trap(number);
        long due = begun + schedule.dueAt(number);
        while (System.nanoTime() < due) {
          LockSupport.parkNanos(due - System.nanoTime());
        }
        socket.send(new DatagramPacket(trap, trap.length, to));
        schedule.sent(number, System.nanoTime() - begun);
      }
    }
    return schedule;
  }
}
