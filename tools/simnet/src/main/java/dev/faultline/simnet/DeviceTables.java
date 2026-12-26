package dev.faultline.simnet;

import java.nio.ByteBuffer;
import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.NavigableMap;
import java.util.TreeMap;
import java.util.function.LongUnaryOperator;
import java.util.function.Supplier;
import org.snmp4j.smi.Counter32;
import org.snmp4j.smi.Counter64;
import org.snmp4j.smi.Gauge32;
import org.snmp4j.smi.Integer32;
import org.snmp4j.smi.Null;
import org.snmp4j.smi.OID;
import org.snmp4j.smi.OctetString;
import org.snmp4j.smi.TimeTicks;
import org.snmp4j.smi.Variable;
import org.snmp4j.smi.VariableBinding;

final class DeviceTables {

  private static final Instant FIRST_DAY = Instant.parse("2026-06-01T00:00:00Z");
  private static final long HUNDRED_DAYS = 8_640_000;
  private static final long LARGEST_32 = 0xffffffffL;
  private static final int OCTETS_IN_A_PACKET = 800;

  private static final String SYSTEM = "1.3.6.1.2.1.1.";
  private static final String INTERFACES = "1.3.6.1.2.1.2.";
  private static final String MORE_INTERFACES = "1.3.6.1.2.1.31.1.1.1.";
  private static final String PHYSICAL = "1.3.6.1.2.1.47.1.1.1.1.";
  private static final String LLDP = "1.0.8802.1.1.2.1.";
  private static final String PRODUCT = "1.3.6.1.4.1.32473.2.1";

  private static final Integer32 ETHERNET = new Integer32(6);
  private static final Integer32 UP = new Integer32(1);
  private static final Integer32 YES = new Integer32(1);
  private static final Integer32 CHASSIS = new Integer32(3);
  private static final Integer32 CHASSIS_LOCAL = new Integer32(7);
  private static final Integer32 PORT_BY_NAME = new Integer32(5);

  private final NavigableMap<OID, Supplier<Variable>> values = new TreeMap<>();
  private final Clock clock;
  private final Instant started;

  DeviceTables(Element element, Clock clock) {
    this.clock = clock;
    started = FIRST_DAY.minusSeconds(new Lot(element.serial()).below("up", HUNDRED_DAYS));
    system(element);
    physical(element);
    value(INTERFACES + "1.0", new Integer32(element.ports().size()));
    element.ports().forEach(port -> port(element, port));
    lldp(element);
  }

  VariableBinding at(OID name) {
    return new VariableBinding(name, values.getOrDefault(name, () -> Null.noSuchInstance).get());
  }

  VariableBinding after(OID name) {
    Map.Entry<OID, Supplier<Variable>> next = values.higherEntry(name);
    return next == null
        ? new VariableBinding(name, Null.endOfMibView)
        : new VariableBinding(next.getKey(), next.getValue().get());
  }

  private void system(Element element) {
    value(SYSTEM + "1.0", text(element.model() + " by " + element.vendor()));
    value(SYSTEM + "2.0", new OID(PRODUCT));
    values.put(
        new OID(SYSTEM + "3.0"),
        () -> new TimeTicks((clock.millis() - started.toEpochMilli()) / 10 & LARGEST_32));
    value(SYSTEM + "4.0", text("noc"));
    value(SYSTEM + "5.0", text(element.name()));
    value(SYSTEM + "6.0", text(element.site()));
    value(SYSTEM + "7.0", new Integer32(6));
  }

  private void physical(Element element) {
    value(PHYSICAL + "2.1", text(element.model()));
    value(PHYSICAL + "4.1", new Integer32(0));
    value(PHYSICAL + "5.1", CHASSIS);
    value(PHYSICAL + "7.1", text(element.name()));
    value(PHYSICAL + "11.1", text(element.serial()));
    value(PHYSICAL + "12.1", text(element.vendor()));
    value(PHYSICAL + "13.1", text(element.model()));
  }

  private void port(Element element, Port port) {
    String index = "." + port.number();
    String basic = INTERFACES + "2.1.";
    value(basic + 1 + index, new Integer32(port.number()));
    value(basic + 2 + index, text("Port " + port.number()));
    value(basic + 3 + index, ETHERNET);
    value(basic + 4 + index, new Integer32(9_000));
    value(basic + 5 + index, new Gauge32(Math.min(port.megabits() * 1_000_000, LARGEST_32)));
    value(basic + 6 + index, address(element, port));
    value(basic + 7 + index, UP);
    value(basic + 8 + index, UP);
    value(basic + 9 + index, new TimeTicks(0));
    counter32(basic + 10 + index, port::octetsIn);
    counter32(basic + 11 + index, seconds -> port.octetsIn(seconds) / OCTETS_IN_A_PACKET);
    value(basic + 13 + index, new Counter32(0));
    value(basic + 14 + index, new Counter32(0));
    counter32(basic + 16 + index, port::octetsOut);
    counter32(basic + 17 + index, seconds -> port.octetsOut(seconds) / OCTETS_IN_A_PACKET);
    value(basic + 19 + index, new Counter32(0));
    value(basic + 20 + index, new Counter32(0));

    value(MORE_INTERFACES + 1 + index, text(port.name()));
    counter64(MORE_INTERFACES + 6 + index, port::octetsIn);
    counter64(MORE_INTERFACES + 7 + index, seconds -> port.octetsIn(seconds) / OCTETS_IN_A_PACKET);
    counter64(MORE_INTERFACES + 10 + index, port::octetsOut);
    counter64(
        MORE_INTERFACES + 11 + index, seconds -> port.octetsOut(seconds) / OCTETS_IN_A_PACKET);
    value(MORE_INTERFACES + 15 + index, new Gauge32(port.megabits()));
    value(MORE_INTERFACES + 17 + index, YES);
    value(MORE_INTERFACES + 18 + index, text(toWhom(element, port)));
    value(MORE_INTERFACES + 19 + index, new TimeTicks(0));
  }

  private void lldp(Element element) {
    value(LLDP + "3.1.0", CHASSIS_LOCAL);
    value(LLDP + "3.2.0", text(element.name()));
    value(LLDP + "3.3.0", text(element.name()));
    for (Port port : element.ports()) {
      value(LLDP + "3.7.1.2." + port.number(), PORT_BY_NAME);
      value(LLDP + "3.7.1.3." + port.number(), text(port.name()));
      value(LLDP + "3.7.1.4." + port.number(), text("Port " + port.number()));
    }
    element
        .neighbours()
        .forEach(
            (port, neighbour) -> {
              String index = ".0." + port + ".1";
              value(LLDP + "4.1.1.4" + index, CHASSIS_LOCAL);
              value(LLDP + "4.1.1.5" + index, text(neighbour.element()));
              value(LLDP + "4.1.1.6" + index, PORT_BY_NAME);
              value(LLDP + "4.1.1.7" + index, text("if" + neighbour.port()));
              value(LLDP + "4.1.1.8" + index, text("Port " + neighbour.port()));
              value(LLDP + "4.1.1.9" + index, text(neighbour.element()));
            });
  }

  private static String toWhom(Element element, Port port) {
    Element.Neighbour neighbour = element.neighbours().get(port.number());
    return neighbour == null ? "" : "to " + neighbour.element();
  }

  private static OctetString address(Element element, Port port) {
    long drawn = new Lot(element.serial()).below("address", 1L << 32);
    return new OctetString(
        ByteBuffer.allocate(6).put((byte) 2).putInt((int) drawn).put((byte) port.number()).array());
  }

  private void value(String name, Variable value) {
    values.put(new OID(name), () -> value);
  }

  private void counter32(String name, LongUnaryOperator count) {
    values.put(new OID(name), () -> new Counter32(count.applyAsLong(seconds()) & LARGEST_32));
  }

  private void counter64(String name, LongUnaryOperator count) {
    values.put(new OID(name), () -> new Counter64(count.applyAsLong(seconds())));
  }

  private long seconds() {
    return clock.instant().getEpochSecond() - started.getEpochSecond();
  }

  private static OctetString text(String value) {
    return new OctetString(value);
  }
}
