package dev.faultline.trapgen;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import org.snmp4j.PDU;
import org.snmp4j.asn1.BER;
import org.snmp4j.asn1.BEROutputStream;
import org.snmp4j.mp.SnmpConstants;
import org.snmp4j.smi.Counter64;
import org.snmp4j.smi.Integer32;
import org.snmp4j.smi.OID;
import org.snmp4j.smi.OctetString;
import org.snmp4j.smi.TimeTicks;
import org.snmp4j.smi.VariableBinding;

final class Traps {

  static final OID NUMBER = new OID("1.3.6.1.2.1.31.1.1.1.6.1");

  private static final int TICKS_PER_SECOND = 100;

  private final Integer32 version = new Integer32(SnmpConstants.version2c);
  private final OctetString community;
  private final int perSecond;

  Traps(String community, int perSecond) {
    this.community = new OctetString(community);
    this.perSecond = perSecond;
  }

  byte[] trap(long number) throws IOException {
    PDU pdu = new PDU();
    pdu.setType(PDU.TRAP);
    pdu.setRequestID(new Integer32((int) (number & Integer.MAX_VALUE)));
    pdu.add(
        new VariableBinding(
            SnmpConstants.sysUpTime,
            new TimeTicks(number * TICKS_PER_SECOND / perSecond & 0xFFFF_FFFFL)));
    pdu.add(new VariableBinding(SnmpConstants.snmpTrapOID, SnmpConstants.linkDown));
    pdu.add(new VariableBinding(NUMBER, new Counter64(number)));
    int length = version.getBERLength() + community.getBERLength() + pdu.getBERLength();
    ByteArrayOutputStream message = new ByteArrayOutputStream(length + 4);
    BER.encodeHeader(message, BER.SEQUENCE, length);
    BEROutputStream content = new BEROutputStream(ByteBuffer.allocate(length));
    version.encodeBER(content);
    community.encodeBER(content);
    pdu.encodeBER(content);
    message.write(content.getBuffer().array(), 0, length);
    return message.toByteArray();
  }
}
