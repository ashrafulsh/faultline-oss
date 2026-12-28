package dev.faultline.intake.adapter.in.tls;

import dev.faultline.intake.adapter.in.tls.Connection.Peer;
import dev.faultline.intake.application.EndingCertificates;
import dev.faultline.intake.application.IntakeCounts;
import dev.faultline.intake.application.SyslogIntake;
import dev.faultline.intake.domain.AddressRange;
import dev.faultline.intake.domain.Anchors.Device;
import dev.faultline.intake.domain.SyslogFrames;
import dev.faultline.intake.domain.SyslogFrames.BadFrame;
import io.micrometer.core.instrument.MeterRegistry;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.cert.X509Certificate;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import jdk.net.ExtendedSocketOptions;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ssl.SslBundle;
import org.springframework.boot.ssl.SslBundles;
import org.springframework.context.SmartLifecycle;
import org.springframework.context.annotation.DependsOn;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@DependsOn("trapListener")
public class SyslogTlsListener implements SmartLifecycle {

  private static final Logger LOG = LoggerFactory.getLogger(SyslogTlsListener.class);
  private static final int MOST = 200;
  private static final int MOST_OF_AN_OPERATOR = 100;
  private static final int WAITING = 50;
  private static final Duration TIME_FOR_THE_HANDSHAKE = Duration.ofSeconds(10);
  private static final Duration TIME_FOR_A_FRAME = Duration.ofSeconds(30);
  private static final int IDLE_SECONDS = 60;
  private static final int SECONDS_BETWEEN_PROBES = 10;
  private static final int PROBES = 3;
  private static final String HANDSHAKE = "handshake";

  private final SyslogIntake intake;
  private final IntakeCounts counts;
  private final EndingCertificates ending;
  private final Clock clock;
  private final int port;
  private final SslBundle own;
  private final SSLContext context;
  private final Set<Connection> open = ConcurrentHashMap.newKeySet();
  private volatile @Nullable ServerSocket server;

  SyslogTlsListener(
      SyslogIntake intake,
      IntakeCounts counts,
      EndingCertificates ending,
      Clock clock,
      SslBundles bundles,
      MeterRegistry metrics,
      @Value("${faultline.syslog.tls-port}") int port)
      throws GeneralSecurityException {
    this.intake = intake;
    this.counts = counts;
    this.ending = ending;
    this.clock = clock;
    this.port = port;
    own = bundles.getBundle("syslog");
    context = SSLContext.getInstance("TLSv1.3");
    context.init(
        own.getManagers().getKeyManagers(), new TrustManager[] {new DeviceTrust(intake)}, null);
    metrics.gauge("faultline.intake.tls.connections", open, Set::size);
  }

  @Override
  public void start() {
    try {
      ServerSocket opened = new ServerSocket();
      opened.bind(new InetSocketAddress(port), WAITING);
      server = opened;
    } catch (IOException taken) {
      throw new UncheckedIOException("cannot listen for syslog over TLS on port " + port, taken);
    }
    Thread.ofPlatform().name("syslog-tls").start(this::listen);
  }

  @Override
  public void stop() {
    try {
      Objects.requireNonNull(server).close();
    } catch (IOException gone) {
      LOG.warn("the port for syslog over TLS did not close", gone);
    }
    open.forEach(Connection::close);
  }

  @Override
  public boolean isRunning() {
    ServerSocket opened = server;
    return opened != null && !opened.isClosed();
  }

  public int port() {
    return Objects.requireNonNull(server).getLocalPort();
  }

  private void listen() {
    while (isRunning()) {
      try {
        admit(Objects.requireNonNull(server).accept());
      } catch (IOException | RuntimeException failure) {
        if (isRunning()) {
          LOG.warn("a connection for syslog over TLS was not accepted", failure);
        }
      }
    }
  }

  private void admit(Socket socket) {
    Connection connection = new Connection(socket, clock.instant());
    if (open.size() >= MOST) {
      counts.refusedConnection("limit");
      connection.close();
      return;
    }
    open.add(connection);
    Thread.ofVirtual().name("syslog-tls-connection").start(() -> serve(connection));
  }

  private void serve(Connection connection) {
    try {
      SSLSocket tls = shakeHands(connection.socket());
      Peer peer = peerOf(tls).orElse(null);
      if (peer == null) {
        counts.refusedConnection(HANDSHAKE);
      } else if (!hasRoomFor(connection, peer)) {
        counts.refusedConnection("limit");
      } else {
        read(tls, connection);
      }
    } catch (BadFrame bad) {
      counts.refusedConnection("frame");
    } catch (IOException gone) {
      if (connection.peer() == null && isRunning()) {
        counts.refusedConnection(HANDSHAKE);
      }
    } catch (RuntimeException failure) {
      LOG.warn("a connection for syslog over TLS ended", failure);
    } finally {
      connection.close();
      open.remove(connection);
    }
  }

  private SSLSocket shakeHands(Socket socket) throws IOException {
    socket.setKeepAlive(true);
    socket.setOption(ExtendedSocketOptions.TCP_KEEPIDLE, IDLE_SECONDS);
    socket.setOption(ExtendedSocketOptions.TCP_KEEPINTERVAL, SECONDS_BETWEEN_PROBES);
    socket.setOption(ExtendedSocketOptions.TCP_KEEPCOUNT, PROBES);
    socket.setSoTimeout((int) TIME_FOR_THE_HANDSHAKE.toMillis());
    SSLSocket tls = (SSLSocket) context.getSocketFactory().createSocket(socket, null, true);
    tls.setUseClientMode(false);
    tls.setEnabledProtocols(new String[] {"TLSv1.3", "TLSv1.2"});
    tls.setNeedClientAuth(true);
    tls.startHandshake();
    return tls;
  }

  private Optional<Peer> peerOf(SSLSocket tls) throws IOException {
    List<X509Certificate> chain =
        Arrays.stream(tls.getSession().getPeerCertificates())
            .map(X509Certificate.class::cast)
            .toList();
    return intake.deviceOf(chain).map(device -> new Peer(chain, device));
  }

  private synchronized boolean hasRoomFor(Connection connection, Peer peer) {
    long theirs =
        open.stream()
            .map(Connection::peer)
            .filter(other -> other != null && other.tenant().equals(peer.tenant()))
            .count();
    if (theirs >= MOST_OF_AN_OPERATOR) {
      return false;
    }
    connection.known(peer);
    return true;
  }

  private List<Peer> endingPeers() {
    return open.stream()
        .map(Connection::peer)
        .filter(peer -> peer != null && ending.isSoon(peer.notAfter()))
        .toList();
  }

  private static void warnOfTheEnd(Peer peer) {
    LOG.warn(
        "the certificate of a device of operator {} ends at {}, its serial number is {}",
        peer.tenant(),
        peer.notAfter(),
        peer.chain().getFirst().getSerialNumber().toString(16));
  }

  private void read(SSLSocket tls, Connection connection) throws IOException {
    String address = AddressRange.sender(connection.socket().getInetAddress());
    Device device = Objects.requireNonNull(connection.peer()).device();
    SyslogFrames frames = new SyslogFrames(tls.getInputStream());
    tls.setSoTimeout(0);
    while (frames.hasNext()) {
      tls.setSoTimeout((int) TIME_FOR_A_FRAME.toMillis());
      intake.receive(address, device, frames.next());
      tls.setSoTimeout(0);
    }
  }

  @Scheduled(fixedDelay = 10, timeUnit = TimeUnit.SECONDS)
  void closeTheEnded() {
    Instant latest = clock.instant().minus(TIME_FOR_THE_HANDSHAKE);
    open.stream().filter(connection -> hasEnded(connection, latest)).forEach(Connection::close);
    ending.devices(endingPeers().size());
  }

  private boolean hasEnded(Connection connection, Instant latest) {
    Peer peer = connection.peer();
    return peer == null
        ? connection.since().isBefore(latest)
        : !intake.deviceOf(peer.chain()).equals(Optional.of(peer.device()));
  }

  @Scheduled(fixedDelay = 1, timeUnit = TimeUnit.HOURS)
  void warnOfTheEnding() throws GeneralSecurityException {
    endingPeers().forEach(SyslogTlsListener::warnOfTheEnd);
    KeyStore store = Objects.requireNonNull(own.getStores().getKeyStore());
    X509Certificate certificate =
        (X509Certificate) store.getCertificate(store.aliases().nextElement());
    Instant end = certificate.getNotAfter().toInstant();
    ending.server(end);
    if (ending.isSoon(end)) {
      LOG.warn("the certificate of the port for syslog over TLS ends at {}", end);
    }
  }
}
