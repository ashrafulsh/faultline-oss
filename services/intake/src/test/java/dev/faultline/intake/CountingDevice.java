package dev.faultline.intake;

import java.io.IOException;
import java.util.concurrent.CompletableFuture;
import org.snmp4j.MessageDispatcherImpl;
import org.snmp4j.PDU;
import org.snmp4j.ScopedPDU;
import org.snmp4j.Snmp;
import org.snmp4j.UserTarget;
import org.snmp4j.event.ResponseEvent;
import org.snmp4j.event.ResponseListener;
import org.snmp4j.mp.MPv3;
import org.snmp4j.mp.SnmpConstants;
import org.snmp4j.security.AuthHMAC192SHA256;
import org.snmp4j.security.PrivAES128;
import org.snmp4j.security.SecurityLevel;
import org.snmp4j.security.SecurityProtocols;
import org.snmp4j.security.SecurityProtocols.SecurityProtocolSet;
import org.snmp4j.security.USM;
import org.snmp4j.security.UsmUser;
import org.snmp4j.smi.Integer32;
import org.snmp4j.smi.OID;
import org.snmp4j.smi.OctetString;
import org.snmp4j.smi.TimeTicks;
import org.snmp4j.smi.UdpAddress;
import org.snmp4j.smi.VariableBinding;
import org.snmp4j.transport.DefaultUdpTransportMapping;

final class CountingDevice {

  private static final int FIRST = 7;
  private static final long PATIENCE = 15_000;

  private CountingDevice() {}

  static CompletableFuture<Boolean> informs(String user, int request, int port) {
    CompletableFuture<Boolean> answered = new CompletableFuture<>();
    try {
      OctetString name = new OctetString(user);
      USM usm =
          new USM(
              new SecurityProtocols(SecurityProtocolSet.maxCompatibility),
              new OctetString(MPv3.createLocalEngineID(name)),
              1);
      usm.addUser(
          new UsmUser(
              name,
              AuthHMAC192SHA256.ID,
              new OctetString(RegistryTest.AUTH),
              PrivAES128.ID,
              new OctetString(RegistryTest.PRIVACY)));
      MPv3 model = new MPv3(usm);
      model.setCurrentMsgID(FIRST);
      MessageDispatcherImpl dispatcher = new MessageDispatcherImpl();
      dispatcher.addMessageProcessingModel(model);
      Snmp device =
          new Snmp(dispatcher, new DefaultUdpTransportMapping(new UdpAddress("127.0.0.1/0")));
      device.listen();
      UserTarget<UdpAddress> target = new UserTarget<>();
      target.setAddress(new UdpAddress("127.0.0.1/" + port));
      target.setVersion(SnmpConstants.version3);
      target.setSecurityLevel(SecurityLevel.AUTH_PRIV);
      target.setSecurityName(name);
      target.setTimeout(PATIENCE);
      ScopedPDU message = new ScopedPDU();
      message.setType(PDU.INFORM);
      message.setRequestID(new Integer32(request));
      message.add(new VariableBinding(SnmpConstants.sysUpTime, new TimeTicks(1)));
      message.add(new VariableBinding(SnmpConstants.snmpTrapOID, new OID(NetSnmp.LINK_DOWN)));
      device.send(
          message,
          target,
          null,
          new ResponseListener() {
            @Override
            public <A extends org.snmp4j.smi.Address> void onResponse(ResponseEvent<A> event) {
              device.cancel(event.getRequest(), this);
              PDU answer = event.getResponse();
              answered.complete(answer != null && answer.getType() == PDU.RESPONSE);
            }
          });
      return answered.whenComplete((done, failure) -> close(device));
    } catch (IOException failed) {
      return CompletableFuture.failedFuture(failed);
    }
  }

  private static void close(Snmp device) {
    Thread.ofVirtual()
        .start(
            () -> {
              try {
                device.close();
              } catch (IOException ignored) {
                Thread.currentThread().interrupt();
              }
            });
  }
}
