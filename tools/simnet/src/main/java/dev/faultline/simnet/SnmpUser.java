package dev.faultline.simnet;

import org.snmp4j.security.AuthHMAC192SHA256;
import org.snmp4j.security.PrivAES128;
import org.snmp4j.security.UsmUser;
import org.snmp4j.smi.OctetString;

record SnmpUser(String name, String authentication, String privacy) {

  UsmUser keys() {
    return new UsmUser(
        new OctetString(name),
        AuthHMAC192SHA256.ID,
        new OctetString(authentication),
        PrivAES128.ID,
        new OctetString(privacy));
  }
}
