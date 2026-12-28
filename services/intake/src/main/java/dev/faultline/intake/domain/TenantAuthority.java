package dev.faultline.intake.domain;

import java.security.cert.X509Certificate;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

public record TenantAuthority(
    UUID id,
    String name,
    X509Certificate certificate,
    String challenge,
    State state,
    int sources,
    int version,
    Instant createdAt,
    Instant updatedAt) {

  public enum State {
    PENDING,
    VERIFIED,
    DELETED
  }

  private static final Duration TIME_FOR_THE_PROOF = Duration.ofHours(24);

  public Instant challengeUntil() {
    return createdAt.plus(TIME_FOR_THE_PROOF);
  }

  public Instant notAfter() {
    return certificate.getNotAfter().toInstant();
  }

  public String fingerprint() {
    return Certificates.fingerprint(certificate);
  }

  public boolean mayEndAChain(Instant now) {
    return state == State.VERIFIED && Certificates.isValid(certificate, now);
  }

  public TenantAuthority in(State next, Instant now) {
    return new TenantAuthority(
        id, name, certificate, challenge, next, sources, version + 1, createdAt, now);
  }
}
