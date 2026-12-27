package dev.faultline.intake.adapter.in.snmp;

import dev.faultline.intake.application.KeyMaker;
import dev.faultline.intake.domain.AuthProtocol;
import dev.faultline.intake.domain.EngineId;
import dev.faultline.intake.domain.EngineLogin;
import dev.faultline.intake.domain.KeyExtension;
import dev.faultline.intake.domain.LocalKeys;
import dev.faultline.intake.domain.Login;
import dev.faultline.intake.domain.Passphrases;
import dev.faultline.intake.domain.PrivacyProtocol;
import java.util.List;
import java.util.Objects;
import org.snmp4j.security.AuthHMAC192SHA256;
import org.snmp4j.security.AuthHMAC256SHA384;
import org.snmp4j.security.AuthHMAC384SHA512;
import org.snmp4j.security.AuthSHA;
import org.snmp4j.security.PrivAES128;
import org.snmp4j.security.PrivAES256;
import org.snmp4j.security.SecurityProtocols;
import org.snmp4j.security.SecurityProtocols.SecurityProtocolSet;
import org.snmp4j.security.UsmUserEntry;
import org.snmp4j.security.nonstandard.PrivAES256With3DESKeyExtension;
import org.snmp4j.smi.OID;
import org.snmp4j.smi.OctetString;
import org.springframework.stereotype.Component;

@Component
class SnmpProtocols implements KeyMaker {

  private final SecurityProtocols protocols = known();

  static SecurityProtocols known() {
    SecurityProtocols protocols = new SecurityProtocols(SecurityProtocolSet.maxCompatibility);
    protocols.removeAll();
    List.of(
            new AuthSHA(),
            new AuthHMAC192SHA256(),
            new AuthHMAC256SHA384(),
            new AuthHMAC384SHA512())
        .forEach(protocols::addAuthenticationProtocol);
    List.of(new PrivAES128(), new PrivAES256(), new PrivAES256With3DESKeyExtension())
        .forEach(protocols::addPrivacyProtocol);
    return protocols;
  }

  @Override
  public LocalKeys make(Login login, Passphrases passphrases, EngineId engine) {
    OID auth = id(login.authProtocol());
    return new LocalKeys(
        Objects.requireNonNull(
            protocols.passwordToKey(auth, new OctetString(passphrases.auth()), engine.bytes())),
        Objects.requireNonNull(
            protocols.passwordToKey(
                privacyId(login), auth, new OctetString(passphrases.privacy()), engine.bytes())));
  }

  static UsmUserEntry user(EngineLogin known) {
    Login login = known.login();
    return new UsmUserEntry(
        known.engine().bytes(),
        new OctetString(login.userName()),
        id(login.authProtocol()),
        known.keys().auth(),
        privacyId(login),
        known.keys().privacy());
  }

  private static OID id(AuthProtocol protocol) {
    return switch (protocol) {
      case SHA_1 -> AuthSHA.ID;
      case SHA_256 -> AuthHMAC192SHA256.ID;
      case SHA_384 -> AuthHMAC256SHA384.ID;
      case SHA_512 -> AuthHMAC384SHA512.ID;
    };
  }

  private static OID privacyId(Login login) {
    if (login.privacyProtocol() == PrivacyProtocol.AES_128) {
      return PrivAES128.ID;
    }
    return login.keyExtension() == KeyExtension.THREE_DES
        ? PrivAES256With3DESKeyExtension.ID
        : PrivAES256.ID;
  }
}
