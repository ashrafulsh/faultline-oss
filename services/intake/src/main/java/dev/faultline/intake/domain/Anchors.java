package dev.faultline.intake.domain;

import java.security.cert.X509Certificate;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface Anchors {

  Anchors NONE = (chain, now) -> Optional.empty();

  Optional<Device> deviceOf(List<X509Certificate> chain, Instant now);

  record Anchor(UUID tenant, X509Certificate certificate, String fingerprint) {

    public Anchor(UUID tenant, X509Certificate certificate) {
      this(tenant, certificate, Certificates.fingerprint(certificate));
    }
  }

  record Device(Anchor anchor, String commonName) {}
}
