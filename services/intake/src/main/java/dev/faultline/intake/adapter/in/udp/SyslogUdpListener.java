package dev.faultline.intake.adapter.in.udp;

import dev.faultline.intake.application.SyslogIntake;
import dev.faultline.intake.domain.AddressRange;
import dev.faultline.intake.domain.RawText;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.net.SocketException;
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
  private static final int RECEIVE_BUFFER = 4 * 1024 * 1024;
  private static final int ONE_BYTE_PAST_THE_LIMIT = RawText.MOST_BYTES + 1;

  private final SyslogIntake intake;
  private final int port;
  private volatile DatagramSocket socket;

  SyslogUdpListener(SyslogIntake intake, @Value("${faultline.syslog.udp-port}") int port) {
    this.intake = intake;
    this.port = port;
  }

  @Override
  public void start() {
    try {
      DatagramSocket opened = new DatagramSocket(new InetSocketAddress(port));
      opened.setReceiveBufferSize(RECEIVE_BUFFER);
      socket = opened;
    } catch (SocketException taken) {
      throw new UncheckedIOException("cannot listen for syslog on port " + port, taken);
    }
    Thread.ofPlatform().name("syslog-udp").start(this::listen);
  }

  @Override
  public void stop() {
    socket.close();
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
      intake.receive(
          AddressRange.sender(packet.getAddress()), packet.getData(), packet.getLength());
    } catch (IOException | RuntimeException failure) {
      if (isRunning()) {
        LOG.warn("a syslog datagram could not be read", failure);
      }
    }
  }
}
