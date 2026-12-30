package dev.faultline.intake.adapter.in.udp;

import dev.faultline.intake.application.FairRoom;
import dev.faultline.intake.application.Quiet;
import dev.faultline.intake.application.SocketQueues;
import dev.faultline.intake.application.SyslogIntake;
import dev.faultline.intake.domain.AddressRange;
import dev.faultline.intake.domain.RawText;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketException;
import java.time.Duration;
import java.util.Arrays;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.SmartLifecycle;
import org.springframework.context.annotation.DependsOn;
import org.springframework.stereotype.Component;

@Component
@DependsOn("trapListener")
public class SyslogUdpListener implements SmartLifecycle {

  private static final Logger LOG = LoggerFactory.getLogger(SyslogUdpListener.class);
  private static final int ONE_BYTE_PAST_THE_LIMIT = RawText.MOST_BYTES + 1;

  private final SyslogIntake intake;
  private final SocketQueues queues;
  private static final Duration LONGEST_GOODBYE = Duration.ofSeconds(1);

  private final int port;
  private final int receiveBuffer;
  private final Quiet quiet = new Quiet();
  private volatile DatagramSocket socket;
  private volatile FairRoom room;
  private Thread reader;

  SyslogUdpListener(
      SyslogIntake intake,
      SocketQueues queues,
      @Value("${faultline.syslog.udp-port}") int port,
      @Value("${faultline.receive-buffer-bytes}") int receiveBuffer) {
    this.intake = intake;
    this.queues = queues;
    this.port = port;
    this.receiveBuffer = receiveBuffer;
  }

  @Override
  public void start() {
    try {
      DatagramSocket opened = new DatagramSocket(new InetSocketAddress(port));
      opened.setReceiveBufferSize(receiveBuffer);
      socket = opened;
      room = new FairRoom("syslog-udp");
      queues.watch(opened.getLocalPort(), room);
    } catch (SocketException taken) {
      throw new UncheckedIOException("cannot listen for syslog on port " + port, taken);
    }
    room.open();
    reader = Thread.ofPlatform().name("syslog-udp-reader").start(this::listen);
  }

  @Override
  public void stop() {
    quiet.await();
    room.close();
    socket.close();
    try {
      reader.join(LONGEST_GOODBYE);
    } catch (InterruptedException hurried) {
      Thread.currentThread().interrupt();
    }
  }

  @Override
  public boolean isRunning() {
    return socket != null && !socket.isClosed();
  }

  public int port() {
    return socket.getLocalPort();
  }

  private void listen() {
    byte[] buffer = new byte[ONE_BYTE_PAST_THE_LIMIT];
    while (isRunning()) {
      receiveOne(new DatagramPacket(buffer, buffer.length));
    }
  }

  private void receiveOne(DatagramPacket packet) {
    try {
      socket.receive(packet);
      quiet.heard();
      InetAddress sender = packet.getAddress();
      byte[] datagram = Arrays.copyOf(packet.getData(), packet.getLength());
      room.offer(
          sender,
          datagram.length,
          () -> intake.receive(AddressRange.sender(sender), datagram, datagram.length));
    } catch (IOException failure) {
      if (isRunning()) {
        LOG.warn("a syslog datagram could not be read", failure);
      }
    }
  }
}
