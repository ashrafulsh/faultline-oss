package dev.faultline.intake.adapter.in.snmp;

import dev.faultline.intake.adapter.in.snmp.TrapUsm.Attempt;
import dev.faultline.intake.application.EventPublisher.Receipt;
import dev.faultline.intake.application.FairRoom;
import dev.faultline.intake.application.LiveRegistry;
import dev.faultline.intake.application.OwnEngineStore;
import dev.faultline.intake.application.Quiet;
import dev.faultline.intake.application.SocketQueues;
import dev.faultline.intake.application.TrapIntake;
import dev.faultline.intake.domain.AddressRange;
import dev.faultline.intake.domain.EngineId;
import dev.faultline.intake.domain.EngineLogin;
import dev.faultline.intake.domain.OwnEngine;
import dev.faultline.intake.domain.QuarantinedEvent;
import dev.faultline.intake.domain.Registry;
import dev.faultline.intake.domain.Rejection;
import dev.faultline.intake.domain.Snmp;
import dev.faultline.intake.domain.Snmp.Cut;
import dev.faultline.intake.domain.SourceChannel;
import io.micrometer.core.instrument.MeterRegistry;
import java.io.IOException;
import java.io.UncheckedIOException;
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
import org.snmp4j.MessageException;
import org.snmp4j.PDU;
import org.snmp4j.TransportStateReference;
import org.snmp4j.mp.MPv2c;
import org.snmp4j.mp.MessageProcessingModel;
import org.snmp4j.mp.SnmpConstants;
import org.snmp4j.mp.StatusInformation;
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
  private static final int LONGEST_USER = 32;
  private static final int HEAP_FOR_A_BYTE = 16;

  private final LiveRegistry sources;
  private final TrapIntake intake;
  private final SocketQueues queues;
  private final Quiet quiet = new Quiet();
  private final TrapUsm trapUsm;
  private final OwnEngineStore engines;
  private final String instance;
  private final int port;
  private final int receiveBuffer;
  private final AtomicInteger buffer;
  private MessageDispatcherImpl dispatcher = new MessageDispatcherImpl();
  private TrapModel model;
  private Registry registry = Registry.EMPTY;
  private volatile @Nullable TrapSocket socket;
  private volatile FairRoom room;
  private boolean isDecoded;
  private boolean isAnswered;
  private boolean isMisplaced;

  TrapListener(
      LiveRegistry sources,
      TrapIntake intake,
      SocketQueues queues,
      TrapUsm trapUsm,
      OwnEngineStore engines,
      MeterRegistry metrics,
      @Value("${faultline.snmp.instance}") String instance,
      @Value("${faultline.snmp.trap-port}") int port,
      @Value("${faultline.receive-buffer-bytes}") int receiveBuffer) {
    this.sources = sources;
    this.intake = intake;
    this.queues = queues;
    this.trapUsm = trapUsm;
    this.engines = engines;
    this.instance = instance;
    this.port = port;
    this.receiveBuffer = receiveBuffer;
    model = new TrapModel(trapUsm);
    buffer = metrics.gauge("faultline.intake.socket.buffer.bytes", new AtomicInteger());
  }

  @Override
  public void start() {
    OwnEngine own = engines.start(instance, EngineId.of(TrapUsm.ownEngine()));
    synchronized (trapUsm) {
      trapUsm.begin(own);
      model = new TrapModel(trapUsm);
      dispatcher = new MessageDispatcherImpl();
      dispatcher.addMessageProcessingModel(new MPv2c());
      dispatcher.addMessageProcessingModel(model);
      dispatcher.addCommandResponder(this);
    }
    sources.follow(own.id(), this::use);
    try {
      TrapSocket opened = new TrapSocket(new UdpAddress("0.0.0.0/" + port));
      opened.addTransportListener(dispatcher);
      dispatcher.addTransportMapping(opened);
      buffer.set(opened.widen());
      room = new FairRoom("traps");
      room.open();
      opened.listen();
      socket = opened;
      queues.watch(port(), room);
    } catch (IOException taken) {
      throw new UncheckedIOException("cannot listen for traps on port " + port, taken);
    }
    if (buffer.get() < receiveBuffer) {
      LOG.warn(
          "the socket for traps got a buffer of {} bytes, not {}: raise net.core.rmem_max",
          buffer.get(),
          receiveBuffer);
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
    quiet.await();
    room.close();
    TrapSocket open;
    synchronized (trapUsm) {
      open = socket;
      socket = null;
    }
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
      trapUsm.begin(intake::mayDiscover);
      model.begin();
      isDecoded = false;
      isAnswered = false;
      isMisplaced = false;
      decode.run();
      if (!isAnswered) {
        explain(AddressRange.sender(sender.getInetAddress()), copy);
      }
    }
  }

  @Override
  public <A extends Address> void processPdu(CommandResponderEvent<A> event) {
    event.setProcessed(true);
    isDecoded = true;
    PDU message = event.getPDU();
    Optional<String> trap = Varbinds.trapOid(message);
    boolean isInform = message.getType() == PDU.INFORM;
    if ((message.getType() != PDU.TRAP && !isInform) || trap.isEmpty()) {
      return;
    }
    SourceChannel channel = isInform ? SourceChannel.SNMP_INFORM : SourceChannel.SNMP_TRAP;
    Receipt answer =
        isInform
            ? new Receipt(
                (long) message.getBERLength() * HEAP_FOR_A_BYTE, () -> answer(event), () -> {})
            : Receipt.NONE;
    Long ticks = Varbinds.ticks(message).orElse(null);
    if (event.getMessageProcessingModel() == MessageProcessingModel.MPv2c) {
      String address =
          AddressRange.sender(((UdpAddress) (Address) event.getPeerAddress()).getInetAddress());
      String community = new String(event.getSecurityName(), StandardCharsets.UTF_8);
      registry
          .version2c(community, address)
          .ifPresentOrElse(
              source ->
                  intake.version2c(source, channel, ticks, content(trap.get(), message), answer),
              () -> intake.unregistered(address, channel));
      isAnswered = true;
      return;
    }
    Attempt attempt = trapUsm.attempt();
    if (attempt == null || event.getSecurityLevel() != SecurityLevel.AUTH_PRIV) {
      return;
    }
    EngineLogin login = login(attempt).orElse(null);
    if (login == null || login.channel() != channel) {
      isMisplaced = true;
      return;
    }
    if (isInform) {
      intake.signedInform(login, ticks, content(trap.get(), message), answer);
    } else {
      intake.signed(login, attempt.boots(), ticks, content(trap.get(), message));
    }
    isAnswered = true;
  }

  private <A extends Address> void answer(CommandResponderEvent<A> event) {
    synchronized (trapUsm) {
      if (socket == null || socket != event.getTransportMapping()) {
        return;
      }
      PDU answer = (PDU) event.getPDU().clone();
      answer.setType(PDU.RESPONSE);
      if (event.getMessageProcessingModel() == MessageProcessingModel.MPv3) {
        model.expectAnswer(event);
      }
      try {
        int status =
            event
                .getMessageDispatcher()
                .returnResponsePdu(
                    event.getMessageProcessingModel(),
                    event.getSecurityModel(),
                    event.getSecurityName(),
                    event.getSecurityLevel(),
                    answer,
                    event.getMaxSizeResponsePDU(),
                    event.getStateReference(),
                    new StatusInformation());
        if (status != SnmpConstants.SNMP_MP_OK) {
          LOG.warn("an INFORM was stored but not answered: status {}", status);
        }
      } catch (MessageException failed) {
        LOG.warn("an INFORM was stored but not answered: {}", failed.toString());
      }
    }
  }

  private static Cut content(String trap, PDU message) {
    return Snmp.cut(trap, Varbinds.content(message));
  }

  private Optional<EngineLogin> login(Attempt attempt) {
    return trapUsm.isOurs(attempt.engine())
        ? registry.informer(name(attempt.user().getValue()))
        : registry.device(
            EngineId.of(attempt.engine().getValue()), name(attempt.user().getValue()));
  }

  private void explain(String address, ByteBuffer message) {
    Attempt attempt = trapUsm.attempt();
    if (attempt == null) {
      intake.rejected(Rejection.MALFORMED, Optional.empty());
      return;
    }
    if (attempt.engine().length() == 0) {
      return;
    }
    if (isClockOfOurs(attempt)) {
      intake.discovery();
      return;
    }
    Rejection reason = reason(attempt);
    if (reason == Rejection.UNKNOWN_ENGINE || reason == Rejection.UNKNOWN_USER) {
      intake.unknownSigner(
          reason,
          login(attempt),
          address,
          trapUsm.isOurs(attempt.engine()) ? SourceChannel.SNMP_INFORM : SourceChannel.SNMP_TRAP,
          EngineId.of(attempt.engine().getValue()),
          name(attempt.user().getValue()),
          sample(message));
      return;
    }
    intake.rejected(reason, login(attempt));
  }

  private boolean isClockOfOurs(Attempt attempt) {
    return attempt.status() == SnmpConstants.SNMPv3_USM_NOT_IN_TIME_WINDOW
        && trapUsm.isOurs(attempt.engine());
  }

  private Rejection reason(Attempt attempt) {
    if (isMisplaced || (model.isInform() && !isDecoded)) {
      return Rejection.UNREGISTERED;
    }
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
      setReceiveBufferSize(receiveBuffer);
      socket.setReceiveBufferSize(receiveBuffer);
      return socket.getReceiveBufferSize();
    }

    @Override
    protected void fireProcessMessage(
        UdpAddress sender, ByteBuffer message, TransportStateReference reference) {
      quiet.heard();
      ByteBuffer kept = ByteBuffer.allocate(message.remaining()).put(message).flip();
      room.offer(
          sender.getInetAddress(),
          kept.remaining(),
          () -> receive(sender, kept, () -> super.fireProcessMessage(sender, kept, reference)));
    }
  }
}
