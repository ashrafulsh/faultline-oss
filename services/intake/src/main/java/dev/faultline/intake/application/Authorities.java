package dev.faultline.intake.application;

import dev.faultline.intake.domain.Anchors.Anchor;
import dev.faultline.intake.domain.Certificates;
import dev.faultline.intake.domain.Login;
import dev.faultline.intake.domain.TenantAuthority;
import dev.faultline.intake.domain.TenantAuthority.State;
import dev.faultline.platform.Uuid7;
import dev.faultline.platform.audit.Audit;
import dev.faultline.platform.tenancy.TenantContext;
import dev.faultline.platform.web.Problems;
import dev.faultline.platform.web.Problems.FieldError;
import dev.faultline.platform.web.Versions;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.ErrorResponseException;

@Component
@Transactional
public class Authorities {

  private static final String OBJECT = "tenant-authority";
  private static final int MOST = 5;
  private static final int CODE_BYTES = 16;
  private static final SecureRandom RANDOM = new SecureRandom();

  private final AuthorityStore store;
  private final RangeStore tenants;
  private final Audit audit;
  private final ApplicationEventPublisher events;
  private final Clock clock;

  Authorities(
      AuthorityStore store,
      RangeStore tenants,
      Audit audit,
      ApplicationEventPublisher events,
      Clock clock) {
    this.store = store;
    this.tenants = tenants;
    this.audit = audit;
    this.events = events;
    this.clock = clock;
  }

  record Seen(String name, String subject, String fingerprint, State state, Instant notAfter) {

    static Seen of(TenantAuthority authority) {
      return new Seen(
          authority.name(),
          authority.certificate().getSubjectX500Principal().getName(),
          authority.fingerprint(),
          authority.state(),
          authority.notAfter());
    }
  }

  @Transactional(readOnly = true)
  public List<TenantAuthority> all() {
    return store.all();
  }

  public TenantAuthority create(@Nullable String name, @Nullable String pem) {
    Instant now = now();
    X509Certificate certificate = read(name, pem, now);
    UUID tenant = TenantContext.current().orElseThrow();
    tenants.lock(tenant);
    if (store.all().size() >= MOST) {
      throw conflict("too-many-authorities", "There is room for 5 authorities. Remove one first.");
    }
    TenantAuthority made =
        new TenantAuthority(
            Uuid7.at(now), name, certificate, code(), State.PENDING, 0, 1, now, now);
    store.add(tenant, made);
    audit.record(
        "tenant-authority.registered", OBJECT, made.id().toString(), null, Seen.of(made), null);
    return made;
  }

  public TenantAuthority prove(UUID id, @Nullable String pem) {
    TenantAuthority before = store.lock(id).orElseThrow(Authorities::notFound);
    Instant now = now();
    if (before.state() != State.PENDING) {
      throw conflict("authority-proven", "This authority is proven already.");
    }
    if (now.isAfter(before.challengeUntil())) {
      throw conflict(
          "proof-too-late",
          "The code was good for 24 hours. Remove the authority and add it again.");
    }
    if (!isProof(before, certificate(pem), now)) {
      String detail =
          "This certificate is not signed by the authority for the code, or is not valid now.";
      throw Problems.refusal(
          HttpStatus.UNPROCESSABLE_CONTENT,
          "proof-refused",
          detail,
          List.of(new FieldError("/certificate", detail)));
    }
    TenantAuthority proven = before.in(State.VERIFIED, now);
    store.prove(proven);
    audit.record(
        "tenant-authority.proven", OBJECT, id.toString(), Seen.of(before), Seen.of(proven), null);
    events.publishEvent(new RegistryChanged());
    return proven;
  }

  public void remove(UUID id, int version) {
    TenantAuthority before = store.lock(id).orElseThrow(Authorities::notFound);
    if (before.version() != version) {
      throw Versions.changedMeanwhile();
    }
    store.remove(before.in(State.DELETED, now()));
    audit.record("tenant-authority.removed", OBJECT, id.toString(), Seen.of(before), null, null);
    events.publishEvent(new RegistryChanged());
  }

  private static boolean isProof(
      TenantAuthority authority, X509Certificate certificate, Instant now) {
    return new CertificatePaths(List.of(new Anchor(authority.id(), authority.certificate())))
        .deviceOf(List.of(certificate), now)
        .filter(device -> device.commonName().equals(authority.challenge()))
        .isPresent();
  }

  private static X509Certificate read(@Nullable String name, @Nullable String pem, Instant now) {
    if (name == null || !Login.isName(name)) {
      Problems.refuse(Map.of("name", "must have 1 to 80 characters in one line"));
    }
    X509Certificate certificate = certificate(pem);
    Certificates.faultOfAuthority(certificate, now)
        .ifPresent(fault -> Problems.refuse(Map.of("certificate", fault)));
    return certificate;
  }

  private static X509Certificate certificate(@Nullable String pem) {
    try {
      return Certificates.read(pem);
    } catch (IllegalArgumentException unreadable) {
      Problems.refuse(Map.of("certificate", unreadable.getMessage()));
      throw unreadable;
    }
  }

  private static String code() {
    byte[] random = new byte[CODE_BYTES];
    RANDOM.nextBytes(random);
    return "faultline-" + HexFormat.of().formatHex(random);
  }

  private static ErrorResponseException conflict(String code, String detail) {
    return Problems.refusal(HttpStatus.CONFLICT, code, detail);
  }

  private static ErrorResponseException notFound() {
    return Problems.refusal(
        HttpStatus.NOT_FOUND, "authority-not-found", "There is no authority with this id.");
  }

  private Instant now() {
    return clock.instant().truncatedTo(ChronoUnit.MICROS);
  }
}
