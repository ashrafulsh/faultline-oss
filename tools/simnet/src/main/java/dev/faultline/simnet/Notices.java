package dev.faultline.simnet;

import dev.faultline.simnet.Plan.Event;
import java.nio.ByteBuffer;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.List;
import org.snmp4j.PDU;
import org.snmp4j.ScopedPDU;
import org.snmp4j.mp.SnmpConstants;
import org.snmp4j.smi.Integer32;
import org.snmp4j.smi.OID;
import org.snmp4j.smi.OctetString;
import org.snmp4j.smi.Variable;
import org.snmp4j.smi.VariableBinding;

final class Notices {

  static final String PRIVATE = "1.3.6.1.4.1.32473.1.";

  private static final String FIELDS = PRIVATE + "10.";
  private static final String INTERFACES = "1.3.6.1.2.1.2.2.1.";
  private static final Integer32 UP = new Integer32(1);
  private static final Integer32 DOWN = new Integer32(2);

  private Notices() {}

  static OID name(Kind kind) {
    return switch (kind) {
      case RAISE -> new OID(PRIVATE + 1);
      case CLEAR -> new OID(PRIVATE + 2);
      case COLD_START -> SnmpConstants.coldStart;
      case LINK_DOWN -> SnmpConstants.linkDown;
      case LINK_UP -> SnmpConstants.linkUp;
      default -> throw new IllegalArgumentException(kind + " is no trap");
    };
  }

  static List<VariableBinding> fields(Event event, Instant raised) {
    return switch (event.kind()) {
      case RAISE, CLEAR ->
          List.of(
              text(FIELDS + 1, event.code()),
              text(FIELDS + 2, event.severity()),
              text(FIELDS + 3, event.resource()),
              text(FIELDS + 4, event.text()),
              field(FIELDS + 5, new Integer32(event.instance())),
              field(FIELDS + 6, dateAndTime(raised)));
      case LINK_DOWN -> link(event.port(), DOWN);
      case LINK_UP -> link(event.port(), UP);
      default -> List.of();
    };
  }

  static PDU pdu(int type, Device device, OID name, List<VariableBinding> fields) {
    ScopedPDU made = new ScopedPDU();
    made.setType(type);
    made.setContextEngineID(device.engine());
    made.add(new VariableBinding(SnmpConstants.sysUpTime, device.ticks()));
    made.add(new VariableBinding(SnmpConstants.snmpTrapOID, name));
    fields.forEach(made::add);
    return made;
  }

  static OctetString dateAndTime(Instant instant) {
    ZonedDateTime time = instant.atZone(ZoneOffset.UTC);
    return new OctetString(
        ByteBuffer.allocate(8)
            .putShort((short) time.getYear())
            .put((byte) time.getMonthValue())
            .put((byte) time.getDayOfMonth())
            .put((byte) time.getHour())
            .put((byte) time.getMinute())
            .put((byte) time.getSecond())
            .put((byte) (time.getNano() / 100_000_000))
            .array());
  }

  private static List<VariableBinding> link(int port, Integer32 state) {
    return List.of(
        field(INTERFACES + "1." + port, new Integer32(port)),
        field(INTERFACES + "7." + port, UP),
        field(INTERFACES + "8." + port, state));
  }

  private static VariableBinding text(String name, String value) {
    return field(name, new OctetString(value));
  }

  private static VariableBinding field(String name, Variable value) {
    return new VariableBinding(new OID(name), value);
  }
}
