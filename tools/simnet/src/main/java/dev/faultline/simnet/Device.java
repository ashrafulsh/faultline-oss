package dev.faultline.simnet;

import java.time.Clock;
import java.time.Instant;
import org.snmp4j.MessageDispatcherImpl;
import org.snmp4j.mp.MPv3;
import org.snmp4j.security.SecurityProtocols;
import org.snmp4j.security.USM;
import org.snmp4j.smi.OctetString;
import org.snmp4j.smi.TimeTicks;

final class Device {

  private static final Instant FIRST_DAY = Instant.parse("2026-06-01T00:00:00Z");
  private static final long HUNDRED_DAYS = 8_640_000;
  private static final long LARGEST_32 = 0xffffffffL;
  private static final long START_OF_2020 = 1_577_836_800;

  private final String name;
  private final Clock clock;
  private final OctetString engine;
  private final int boots;
  private final MessageDispatcherImpl dispatcher;
  private final Instant firstStarted;
  private volatile Instant started;
  private volatile boolean isMuted;

  Device(String name, String serial, Clock clock, SnmpUser... users) {
    this.name = name;
    this.clock = clock;
    firstStarted = FIRST_DAY.minusSeconds(new Lot(serial).below("up", HUNDRED_DAYS));
    started = firstStarted;
    engine = new OctetString(EngineIds.of(name));
    boots = Math.toIntExact(clock.instant().getEpochSecond() - START_OF_2020);
    USM known = users();
    for (SnmpUser user : users) {
      known.addUser(user.keys(), engine);
    }
    dispatcher = dispatcher(known);
  }

  static MessageDispatcherImpl dispatcher(USM users) {
    MessageDispatcherImpl made = new MessageDispatcherImpl();
    made.addMessageProcessingModel(new MPv3(users));
    return made;
  }

  USM users() {
    return new USM(SecurityProtocols.getInstance().addDefaultProtocols(), engine, boots);
  }

  String name() {
    return name;
  }

  OctetString engine() {
    return engine;
  }

  MessageDispatcherImpl dispatcher() {
    return dispatcher;
  }

  long seconds() {
    return clock.instant().getEpochSecond() - started.getEpochSecond();
  }

  TimeTicks ticks() {
    return new TimeTicks((clock.millis() - started.toEpochMilli()) / 10 & LARGEST_32);
  }

  void restart() {
    started = clock.instant();
  }

  void renew() {
    started = firstStarted;
    isMuted = false;
  }

  boolean isMuted() {
    return isMuted;
  }

  void mute(boolean muted) {
    isMuted = muted;
  }
}
