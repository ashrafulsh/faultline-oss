package dev.faultline.spikes;

import java.io.IOException;
import java.net.SocketException;
import java.nio.ByteBuffer;
import java.util.concurrent.atomic.AtomicLong;
import org.snmp4j.CommandResponder;
import org.snmp4j.MessageDispatcherImpl;
import org.snmp4j.PDU;
import org.snmp4j.ScopedPDU;
import org.snmp4j.Snmp;
import org.snmp4j.TransportStateReference;
import org.snmp4j.UserTarget;
import org.snmp4j.event.ResponseEvent;
import org.snmp4j.mp.MPv3;
import org.snmp4j.mp.SnmpConstants;
import org.snmp4j.security.AuthHMAC192SHA256;
import org.snmp4j.security.PrivAES128;
import org.snmp4j.security.SecurityLevel;
import org.snmp4j.security.SecurityProtocols;
import org.snmp4j.security.USM;
import org.snmp4j.security.UsmUser;
import org.snmp4j.smi.OID;
import org.snmp4j.smi.OctetString;
import org.snmp4j.smi.TimeTicks;
import org.snmp4j.smi.UdpAddress;
import org.snmp4j.smi.VariableBinding;
import org.snmp4j.transport.DefaultUdpTransportMapping;

final class SnmpEngine {

  static final OID EXAMPLE_TRAP = new OID("1.3.6.1.4.1.32473.1.0.1");
  static final OID MARK = new OID("1.3.6.1.4.1.32473.1.1");

  private final OctetString engineId;
  private final USM users;
  private final MessageDispatcherImpl dispatcher;

  SnmpEngine(OctetString engineId, int boots) {
    SecurityProtocols protocols = SecurityProtocols.getInstance().addDefaultProtocols();
    this.engineId = engineId;
    users = new USM(protocols, engineId, boots);
    dispatcher = new MessageDispatcherImpl();
    dispatcher.addMessageProcessingModel(new MPv3(users));
  }

  static OctetString deviceEngine(int number) {
    return new OctetString(
        ByteBuffer.allocate(12)
            .putInt(0x80007ed9)
            .put((byte) 5)
            .position(8)
            .putInt(number)
            .array());
  }

  USM users() {
    return users;
  }

  SnmpEngine user(String name, OctetString authoritativeEngine) {
    OctetString password = new OctetString(System.getenv("SNMP_PASSWORD"));
    OctetString userName = new OctetString(name);
    users.addUser(
        new UsmUser(userName, AuthHMAC192SHA256.ID, password, PrivAES128.ID, password),
        authoritativeEngine);
    return this;
  }

  BufferedTransport listen(int port, int receiveBuffer, CommandResponder responder)
      throws IOException {
    BufferedTransport transport = new BufferedTransport(new UdpAddress("0.0.0.0/" + port));
    transport.setReceiveBufferSize(receiveBuffer);
    transport.addTransportListener(dispatcher);
    dispatcher.addTransportMapping(transport);
    dispatcher.addCommandResponder(responder);
    transport.listen();
    return transport;
  }

  static final class BufferedTransport extends DefaultUdpTransportMapping {

    private final AtomicLong datagrams = new AtomicLong();

    BufferedTransport(UdpAddress address) throws IOException {
      super(address);
    }

    long datagrams() {
      return datagrams.get();
    }

    int grantedReceiveBuffer() throws SocketException {
      return socket.getReceiveBufferSize();
    }

    @Override
    protected void fireProcessMessage(
        UdpAddress sender, ByteBuffer message, TransportStateReference reference) {
      datagrams.incrementAndGet();
      super.fireProcessMessage(sender, message, reference);
    }
  }

  Snmp sender(DefaultUdpTransportMapping transport) {
    return new Snmp(dispatcher, transport);
  }

  static UserTarget<UdpAddress> target(UdpAddress address, String user, OctetString engine) {
    UserTarget<UdpAddress> target =
        new UserTarget<>(
            address, new OctetString(user), engine.getValue(), SecurityLevel.AUTH_PRIV);
    target.setVersion(SnmpConstants.version3);
    return target;
  }

  ResponseEvent<UdpAddress> send(Snmp session, int type, UserTarget<UdpAddress> target, String mark)
      throws IOException {
    ScopedPDU message = new ScopedPDU();
    message.setType(type);
    message.setContextEngineID(engineId);
    message.add(new VariableBinding(SnmpConstants.sysUpTime, new TimeTicks(1)));
    message.add(new VariableBinding(SnmpConstants.snmpTrapOID, EXAMPLE_TRAP));
    message.add(new VariableBinding(MARK, new OctetString(mark)));
    return session.send(message, target);
  }

  static String mark(PDU message) {
    return String.valueOf(message.getVariable(MARK));
  }
}
