package dev.faultline.intake.adapter.in.snmp;

import dev.faultline.intake.application.DeviceClocks;
import dev.faultline.intake.domain.EngineClock;
import dev.faultline.intake.domain.EngineId;
import dev.faultline.intake.domain.EngineLogin;
import dev.faultline.intake.domain.OwnEngine;
import dev.faultline.intake.domain.Registry;
import java.io.IOException;
import java.security.SecureRandom;
import java.time.Clock;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.BooleanSupplier;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.snmp4j.TransportStateReference;
import org.snmp4j.asn1.BERInputStream;
import org.snmp4j.asn1.BEROutputStream;
import org.snmp4j.mp.SnmpConstants;
import org.snmp4j.mp.StatusInformation;
import org.snmp4j.security.SecurityLevel;
import org.snmp4j.security.SecurityModel;
import org.snmp4j.security.SecurityParameters;
import org.snmp4j.security.SecurityStateReference;
import org.snmp4j.security.USM;
import org.snmp4j.security.UsmSecurityParameters;
import org.snmp4j.security.UsmTimeEntry;
import org.snmp4j.smi.Integer32;
import org.snmp4j.smi.OctetString;
import org.springframework.stereotype.Component;

@Component("trapUsm")
class TrapUsm extends USM implements DeviceClocks {

  record Attempt(OctetString engine, OctetString user, int level, int boots, int status) {}

  private static final int WINDOW_SECONDS = 150;

  private final transient Clock clock;
  private final transient Map<EngineId, EngineLogin> known = new HashMap<>();
  private transient @Nullable EngineId ours;
  private transient @Nullable Attempt attempt;
  private transient BooleanSupplier mayDiscover = () -> false;

  TrapUsm(Clock clock) {
    super(SnmpProtocols.known(), new OctetString(ownEngine()), 0);
    this.clock = clock;
    setEngineDiscoveryEnabled(false);
  }

  synchronized void begin(OwnEngine own) {
    ours = own.id();
    setLocalEngine(name(ours), own.boots(), 0);
    getTimeTable().addEntry(new UsmTimeEntry(name(ours), 0, 0));
  }

  boolean isOurs(OctetString engine) {
    return ours != null && ours.equals(EngineId.of(engine.getValue()));
  }

  static byte[] ownEngine() {
    byte[] engine = {(byte) 0x80, 0x00, 0x7e, (byte) 0xd9, 0x05, 0, 0, 0, 0, 0, 0, 0, 0};
    byte[] rest = new byte[Long.BYTES];
    new SecureRandom().nextBytes(rest);
    System.arraycopy(rest, 0, engine, engine.length - rest.length, rest.length);
    return engine;
  }

  synchronized void use(Registry registry) {
    List<EngineLogin> gone =
        known.values().stream()
            .filter(
                login ->
                    registry
                        .device(login.engine())
                        .filter(now -> isSameOwner(login, now))
                        .isEmpty())
            .toList();
    gone.forEach(
        login -> {
          known.remove(login.engine());
          getTimeTable().removeEntry(name(login.engine()));
        });
    registry.devices().stream()
        .filter(login -> !known.containsKey(login.engine()))
        .forEach(login -> getTimeTable().addEntry(entry(login)));
    registry.devices().forEach(login -> known.put(login.engine(), login));
    getUserTable()
        .setUsers(
            Stream.concat(registry.devices().stream(), registry.informers().stream())
                .map(SnmpProtocols::user)
                .toList());
  }

  private static boolean isSameOwner(EngineLogin one, EngineLogin other) {
    return one.sender().source().equals(other.sender().source())
        && one.ownedSince().equals(other.ownedSince());
  }

  private static UsmTimeEntry entry(EngineLogin login) {
    EngineClock clock = login.clock();
    if (clock == null) {
      return new UsmTimeEntry(name(login.engine()), 0, 0);
    }
    UsmTimeEntry entry = new UsmTimeEntry(name(login.engine()), clock.boots(), clock.seconds());
    entry.setLatestReceivedTime(clock.latest());
    return entry;
  }

  private static OctetString name(EngineId engine) {
    return new OctetString(engine.bytes());
  }

  @Override
  public synchronized Optional<EngineClock> of(EngineId engine) {
    UsmTimeEntry now = getTimeTable().getTime(name(engine));
    UsmTimeEntry entry = getTimeTable().getEntry(name(engine));
    return now == null || entry == null
        ? Optional.empty()
        : Optional.of(
            new EngineClock(
                entry.getEngineBoots(),
                Math.max(0, now.getLatestReceivedTime()),
                Math.max(0, entry.getLatestReceivedTime()),
                clock.instant()));
  }

  @Override
  public synchronized void forget(EngineId engine) {
    if (known.containsKey(engine)) {
      getTimeTable().addEntry(new UsmTimeEntry(name(engine), 0, 0));
    }
  }

  void begin(BooleanSupplier mayDiscover) {
    attempt = null;
    this.mayDiscover = mayDiscover;
  }

  @Nullable Attempt attempt() {
    return attempt;
  }

  @Override
  public int processIncomingMsg(
      int snmpVersion,
      int maxMessageSize,
      SecurityParameters securityParameters,
      SecurityModel securityModel,
      int securityLevel,
      BERInputStream wholeMsg,
      TransportStateReference tmStateReference,
      OctetString securityEngineID,
      OctetString securityName,
      BEROutputStream scopedPDU,
      Integer32 maxSizeResponseScopedPDU,
      SecurityStateReference securityStateReference,
      StatusInformation statusInfo)
      throws IOException {
    UsmSecurityParameters message = (UsmSecurityParameters) securityParameters;
    OctetString engine = new OctetString(message.getAuthoritativeEngineID());
    if (engine.length() == 0 && !mayDiscover.getAsBoolean()) {
      attempt =
          new Attempt(
              engine,
              new OctetString(message.getUserName()),
              securityLevel,
              message.getAuthoritativeEngineBoots(),
              SnmpConstants.SNMPv3_USM_ERROR);
      return SnmpConstants.SNMPv3_USM_ERROR;
    }
    boolean isOld = isOlderThanTheWindow(engine, message);
    int status =
        super.processIncomingMsg(
            snmpVersion,
            maxMessageSize,
            securityParameters,
            securityModel,
            securityLevel,
            wholeMsg,
            tmStateReference,
            securityEngineID,
            securityName,
            scopedPDU,
            maxSizeResponseScopedPDU,
            securityStateReference,
            statusInfo);
    if (status == SnmpConstants.SNMPv3_USM_OK
        && securityLevel == SecurityLevel.AUTH_PRIV
        && isOld) {
      status = SnmpConstants.SNMPv3_USM_NOT_IN_TIME_WINDOW;
    }
    attempt =
        new Attempt(
            engine,
            new OctetString(message.getUserName()),
            securityLevel,
            message.getAuthoritativeEngineBoots(),
            status);
    return status;
  }

  private boolean isOlderThanTheWindow(OctetString engine, UsmSecurityParameters message) {
    UsmTimeEntry latest = getTimeTable().getEntry(engine);
    UsmTimeEntry now = getTimeTable().getTime(engine);
    return latest != null
        && now != null
        && message.getAuthoritativeEngineBoots() == latest.getEngineBoots()
        && message.getAuthoritativeEngineTime() <= latest.getLatestReceivedTime()
        && message.getAuthoritativeEngineTime() < now.getLatestReceivedTime() - WINDOW_SECONDS;
  }
}
