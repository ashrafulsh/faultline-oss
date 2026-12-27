package dev.faultline.intake.adapter.in.snmp;

import dev.faultline.intake.domain.Varbind;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import org.snmp4j.PDU;
import org.snmp4j.mp.SnmpConstants;
import org.snmp4j.smi.Counter64;
import org.snmp4j.smi.IpAddress;
import org.snmp4j.smi.OID;
import org.snmp4j.smi.OctetString;
import org.snmp4j.smi.SMIConstants;
import org.snmp4j.smi.TimeTicks;
import org.snmp4j.smi.Variable;
import org.snmp4j.smi.VariableBinding;

final class Varbinds {

  private Varbinds() {}

  static Optional<String> trapOid(PDU message) {
    return message.getVariable(SnmpConstants.snmpTrapOID) instanceof OID trap
        ? Optional.of(trap.toDottedString())
        : Optional.empty();
  }

  static Optional<Long> ticks(PDU message) {
    return message.getVariable(SnmpConstants.sysUpTime) instanceof TimeTicks up
        ? Optional.of(up.getValue())
        : Optional.empty();
  }

  static List<Varbind> content(PDU message) {
    return message.getVariableBindings().stream()
        .filter(
            binding ->
                !SnmpConstants.sysUpTime.equals(binding.getOid())
                    && !SnmpConstants.snmpTrapOID.equals(binding.getOid()))
        .map(Varbinds::varbind)
        .toList();
  }

  private static Varbind varbind(VariableBinding binding) {
    String oid = binding.getOid().toDottedString();
    Variable value = binding.getVariable();
    return switch (value.getSyntax()) {
      case SMIConstants.SYNTAX_INTEGER -> new Varbind(oid, "Integer32", number(value));
      case SMIConstants.SYNTAX_COUNTER32 -> new Varbind(oid, "Counter32", number(value));
      case SMIConstants.SYNTAX_GAUGE32 -> new Varbind(oid, "Gauge32", number(value));
      case SMIConstants.SYNTAX_TIMETICKS -> new Varbind(oid, "TimeTicks", number(value));
      case SMIConstants.SYNTAX_COUNTER64 ->
          new Varbind(oid, "Counter64", Long.toUnsignedString(((Counter64) value).getValue()));
      case SMIConstants.SYNTAX_IPADDRESS ->
          new Varbind(oid, "IpAddress", ((IpAddress) value).getInetAddress().getHostAddress());
      case SMIConstants.SYNTAX_OBJECT_IDENTIFIER ->
          new Varbind(oid, "ObjectIdentifier", ((OID) value).toDottedString());
      case SMIConstants.SYNTAX_OCTET_STRING -> text(oid, ((OctetString) value).getValue());
      case SMIConstants.SYNTAX_OPAQUE ->
          new Varbind(oid, "Opaque", hex(((OctetString) value).getValue()));
      default -> new Varbind(oid, "Null", "");
    };
  }

  private static String number(Variable value) {
    return Long.toString(value.toLong());
  }

  private static Varbind text(String oid, byte[] bytes) {
    try {
      String text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
      if (text.chars().noneMatch(Varbinds::isNoText)) {
        return new Varbind(oid, "OctetString", text);
      }
    } catch (CharacterCodingException binary) {
      return new Varbind(oid, "OctetStringHex", hex(bytes));
    }
    return new Varbind(oid, "OctetStringHex", hex(bytes));
  }

  private static boolean isNoText(int character) {
    return Character.isISOControl(character)
        && character != '\t'
        && character != '\n'
        && character != '\r';
  }

  private static String hex(byte[] bytes) {
    return HexFormat.of().formatHex(bytes);
  }
}
