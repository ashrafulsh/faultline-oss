package dev.faultline.trapgen;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.net.SocketTimeoutException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;

final class Sink implements AutoCloseable {

  static final int BUFFER = 4 * 1024 * 1024;

  private static final int LARGEST = 65_535;
  private static final int SPACE = ' ';

  private final DatagramSocket socket;

  Sink(int port) throws IOException {
    socket = new DatagramSocket(null);
    socket.setReceiveBufferSize(BUFFER);
    socket.bind(new InetSocketAddress(port));
  }

  int port() {
    return socket.getLocalPort();
  }

  long countUntilQuiet(Duration quiet) throws IOException {
    DatagramPacket packet = new DatagramPacket(new byte[LARGEST], LARGEST);
    socket.setSoTimeout(0);
    socket.receive(packet);
    long received = 1;
    socket.setSoTimeout((int) quiet.toMillis());
    try {
      while (true) {
        packet.setLength(LARGEST);
        socket.receive(packet);
        received++;
      }
    } catch (SocketTimeoutException silence) {
      return received;
    }
  }

  long dropped() throws IOException {
    return dropped(port(), Files.readString(Path.of("/proc/net/udp")))
        + dropped(port(), Files.readString(Path.of("/proc/net/udp6")));
  }

  static long dropped(int port, String table) {
    String local = ":%04X ".formatted(port);
    return table
        .lines()
        .skip(1)
        .map(String::strip)
        .filter(
            line ->
                line.substring(0, line.indexOf(SPACE, line.indexOf(SPACE) + 1) + 1).endsWith(local))
        .mapToLong(line -> Long.parseLong(line.substring(line.lastIndexOf(SPACE) + 1)))
        .sum();
  }

  @Override
  public void close() {
    socket.close();
  }
}
