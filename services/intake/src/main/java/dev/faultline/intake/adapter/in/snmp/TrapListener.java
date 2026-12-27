package dev.faultline.intake.adapter.in.snmp;

import dev.faultline.intake.adapter.in.snmp.TrapUsm.Attempt;
import dev.faultline.intake.application.LiveRegistry;
import dev.faultline.intake.application.TrapIntake;
import dev.faultline.intake.domain.AddressRange;
import dev.faultline.intake.domain.EngineId;
import dev.faultline.intake.domain.EngineLogin;
import dev.faultline.intake.domain.QuarantinedEvent;
import dev.faultline.intake.domain.Registry;
import dev.faultline.intake.domain.Rejection;
import dev.faultline.intake.domain.Snmp;
import dev.faultline.intake.domain.Snmp.Cut;
import io.micrometer.core.instrument.MeterRegistry;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.SocketException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.snmp4j.CommandResponder;
import org.snmp4j.CommandResponderEvent;
import org.snmp4j.MessageDispatcherImpl;
import org.snmp4j.PDU;
import org.snmp4j.TransportStateReference;
import org.snmp4j.mp.MPv2c;
import org.snmp4j.mp.MPv3;
import org.snmp4j.mp.MessageProcessingModel;
import org.snmp4j.mp.SnmpConstants;
import org.snmp4j.security.SecurityLevel;
import org.snmp4j.smi.Address;
import org.snmp4j.smi.UdpAddress;
import org.snmp4j.transport.DefaultUdpTransportMapping;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;

@Component
public class TrapListener implements SmartLifecycle, CommandResponder {

  private static final Logger LOG = LoggerFactory.getLogger(TrapListener.class);
  private static final int RECEIVE_BUFFER = 4 * 1024 * 1024;
  private static final int LONGEST_USER = 32;

  private final LiveRegistry sources;
  private final TrapIntake intake;
  private final TrapUsm trapUsm;
  private final MessageDispatcherImpl dispatcher = new MessageDispatcherImpl();
  private final int port;
  private final AtomicInteger buffer;
  private Registry registry = Registry.EMPTY;
  private volatile @Nullable TrapSocket socket;
  private boolean isDecoded;
  private boolean isAnswered;

  TrapListener(
      LiveRegistry sources,
      TrapIntake intake,
      TrapUsm trapUsm,
      MeterRegistry metrics,
      @Value("${faultline.snmp.trap-port}") int port) {
    this.sources = sources;
    this.intake = intake;
    this.trapUsm = trapUsm;
    this.port = port;
    buffer = metrics.gauge("faultline.intake.socket.buffer.bytes", new AtomicInteger());
    dispatcher.addMessageProcessingModel(new MPv2c());
    dispatcher.addMessageProcessingModel(new MPv3(trapUsm));
    dispatcher.addCommandResponder(this);
  }

  @Override
  public void start() {
    sources.follow(this::use);
    try {
      TrapSocket opened = new TrapSocket(new UdpAddress("0.0.0.0/" + port));
      opened.addTransportListener(dispatcher);
      dispatcher.addTransportMapping(opened);
      buffer.set(opened.widen());
      opened.listen();
      socket = opened;
    } catch (IOException taken) {
      throw new UncheckedIOException("cannot listen for traps on port " + port, taken);
    }
    if (buffer.get() < RECEIVE_BUFFER) {
      LOG.warn(
          "the socket for traps got a buffer of {} bytes, not {}: raise net.core.rmem_max",
          buffer.get(),
          RECEIVE_BUFFER);
    }
  }

  private void use(Registry loaded) {
    synchronized (trapUsm) {
      trapUsm.use(loaded);
      registry = loaded;
    }
  }

  @Override
  public void stop() {
    TrapSocket open = socket;
    socket = null;
    try {
      if (open != null) {
        dispatcher.removeTransportMapping(open);
        open.close();
      }
    } catch (IOException ignored) {
      LOG.warn("the socket for traps did not close: {}", ignored.toString());
    }
  }

  @Override
  public boolean isRunning() {
    return socket != null;
  }

  public int port() {
    return socket.getListenAddress().getPort();
  }

  private void receive(UdpAddress sender, ByteBuffer message, Runnable decode) {
    ByteBuffer copy = message.duplicate();
    synchronized (trapUsm) {
      trapUsm.begin();
      isDecoded = false;
      isAnswered = false;
      decode.run();
      if (!isAnswered) {
        explain(address(sender.getInetAddress()), copy);
      }
    }
  }

  @Override
  public <A extends Address> void processPdu(CommandResponderEvent<A> event) {
    event.setProcessed(true);
    isDecoded = true;
    PDU message = event.getPDU();
    Optional<String> trap = Varbinds.trapOid(message);
    if (message.getType() != PDU.TRAP || trap.isEmpty()) {
      return;
    }
    Long ticks = Varbinds.ticks(message).orElse(null);
    if (event.getMessageProcessingModel() == MessageProcessingModel.MPv2c) {
      String address = address(((UdpAddress) (Address) event.getPeerAddress()).getInetAddress());
      String community = new String(event.getSecurityName(), StandardCharsets.UTF_8);
      registry
          .version2c(community, address)
          .ifPresentOrElse(
              source -> intake.version2c(source, ticks, content(trap.get(), message)),
              () -> intake.unregistered(address));
      isAnswered = true;
      return;
    }
    Attempt attempt = trapUsm.attempt();
    if (attempt == null || event.getSecurityLevel() != SecurityLevel.AUTH_PRIV) {
      return;
    }
    login(attempt)
        .ifPresent(
            login -> {
              intake.signed(login, attempt.boots(), ticks, content(trap.get(), message));
              isAnswered = true;
            });
  }

  private static Cut content(String trap, PDU message) {
    return Snmp.cut(trap, Varbinds.content(message));
  }

  private Optional<EngineLogin> login(Attempt attempt) {
    return registry.engine(EngineId.of(attempt.engine().getValue()));
  }

  private void explain(String address, ByteBuffer message) {
    Attempt attempt = trapUsm.attempt();
    if (attempt == null) {
      intake.rejected(Rejection.MALFORMED, Optional.empty());
      return;
    }
    if (attempt.engine().length() == 0) {
      intake.discovery();
      return;
    }
    Rejection reason = reason(attempt);
    if (reason == Rejection.UNKNOWN_ENGINE || reason == Rejection.UNKNOWN_USER) {
      intake.unknownSigner(
          reason,
          address,
          EngineId.of(attempt.engine().getValue()),
          name(attempt.user().getValue()),
          sample(message));
      return;
    }
    intake.rejected(reason, login(attempt));
  }

  private Rejection reason(Attempt attempt) {
    return switch (attempt.status()) {
      case SnmpConstants.SNMPv3_USM_UNKNOWN_ENGINEID -> Rejection.UNKNOWN_ENGINE;
      case SnmpConstants.SNMPv3_USM_UNKNOWN_SECURITY_NAME -> Rejection.UNKNOWN_USER;
      case SnmpConstants.SNMPv3_USM_AUTHENTICATION_FAILURE -> Rejection.BAD_DIGEST;
      case SnmpConstants.SNMPv3_USM_NOT_IN_TIME_WINDOW -> Rejection.NOT_IN_WINDOW;
      case SnmpConstants.SNMPv3_USM_DECRYPTION_ERROR -> Rejection.DECRYPT;
      case SnmpConstants.SNMPv3_USM_UNSUPPORTED_SECURITY_LEVEL -> Rejection.UNSUPPORTED_LEVEL;
      default ->
          attempt.level() != SecurityLevel.AUTH_PRIV
              ? Rejection.UNSUPPORTED_LEVEL
              : isDecoded ? Rejection.MALFORMED : Rejection.DECRYPT;
    };
  }

  private static String address(InetAddress address) {
    return AddressRange.canonical(address.getHostAddress().replaceFirst("%.*", "")).orElseThrow();
  }

  private static String name(byte[] user) {
    byte[] shown = user.length > LONGEST_USER ? Arrays.copyOf(user, LONGEST_USER) : user;
    String text = new String(shown, StandardCharsets.US_ASCII);
    return text.matches("[\\x21-\\x7E]*") ? text : HexFormat.of().formatHex(shown);
  }

  private static byte[] sample(ByteBuffer message) {
    byte[] sample = new byte[Math.min(message.remaining(), QuarantinedEvent.MOST_SAMPLE_BYTES)];
    message.get(sample);
    return sample;
  }

  private final class TrapSocket extends DefaultUdpTransportMapping {

    TrapSocket(UdpAddress address) throws IOException {
      super(address);
    }

    int widen() throws SocketException {
      setReceiveBufferSize(RECEIVE_BUFFER);
      socket.setReceiveBufferSize(RECEIVE_BUFFER);
      return socket.getReceiveBufferSize();
    }

    @Override
    protected void fireProcessMessage(
        UdpAddress sender, ByteBuffer message, TransportStateReference reference) {
      receive(sender, message, () -> super.fireProcessMessage(sender, message, reference));
    }
  }
}
