package dev.faultline.intake.adapter.in.tls;

import dev.faultline.intake.domain.Anchors.Device;
import java.io.IOException;
import java.net.Socket;
import java.security.cert.X509Certificate;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

final class Connection {

  record Peer(List<X509Certificate> chain, Device device) {

    UUID tenant() {
      return device.anchor().tenant();
    }

    Instant notAfter() {
      return chain.stream()
          .map(certificate -> certificate.getNotAfter().toInstant())
          .min(Comparator.naturalOrder())
          .orElseThrow();
    }
  }

  private final Socket socket;
  private final Instant since;
  private volatile @Nullable Peer peer;

  Connection(Socket socket, Instant since) {
    this.socket = socket;
    this.since = since;
  }

  Socket socket() {
    return socket;
  }

  Instant since() {
    return since;
  }

  @Nullable Peer peer() {
    return peer;
  }

  void known(Peer peer) {
    this.peer = peer;
  }

  void close() {
    try {
      socket.close();
    } catch (IOException gone) {
      peer = null;
    }
  }
}
