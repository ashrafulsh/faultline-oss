package dev.faultline.intake.adapter.in.snmp;

import org.snmp4j.CommandResponderEvent;
import org.snmp4j.PDU;
import org.snmp4j.ScopedPDU;
import org.snmp4j.mp.MPv3;
import org.snmp4j.mp.MutableStateReference;
import org.snmp4j.mp.PduHandle;
import org.snmp4j.mp.SnmpConstants;
import org.snmp4j.mp.StateReference;
import org.snmp4j.mp.StatusInformation;
import org.snmp4j.security.SecurityModel;
import org.snmp4j.security.SecurityStateReference;
import org.snmp4j.security.USM;
import org.snmp4j.smi.Address;
import org.snmp4j.smi.Integer32;
import org.snmp4j.smi.OctetString;

final class TrapModel extends MPv3 {

  private boolean isInform;

  TrapModel(USM usm) {
    super(usm);
  }

  void begin() {
    isInform = false;
  }

  boolean isInform() {
    return isInform;
  }

  @Override
  public <A extends Address> Integer validatePreparedPDU(
      OctetString securityName,
      Integer32 securityLevel,
      ScopedPDU message,
      HeaderData header,
      OctetString securityEngineID,
      SecurityModel securityModel,
      StateReference<A> sender,
      SecurityStateReference securityState,
      PduHandle handle,
      MutableStateReference<A> found,
      StatusInformation statusInformation) {
    isInform = message.getType() == PDU.INFORM;
    Integer status =
        super.validatePreparedPDU(
            securityName,
            securityLevel,
            message,
            header,
            securityEngineID,
            securityModel,
            sender,
            securityState,
            handle,
            found,
            statusInformation);
    if (message.isConfirmedPdu() && status == SnmpConstants.SNMP_MP_OK) {
      releaseStateReference(handle);
    }
    return status;
  }

  <A extends Address> void expectAnswer(CommandResponderEvent<A> event) {
    StateReference<A> sender = event.getStateReference();
    sender.setPduHandle(event.getPduHandle());
    super.validatePreparedPDU(
        new OctetString(sender.getSecurityName()),
        new Integer32(sender.getSecurityLevel()),
        (ScopedPDU) event.getPDU(),
        new HeaderData() {},
        new OctetString(sender.getSecurityEngineID()),
        sender.getSecurityModel(),
        sender,
        sender.getSecurityStateReference(),
        event.getPduHandle(),
        new MutableStateReference<>(),
        new StatusInformation());
  }
}
