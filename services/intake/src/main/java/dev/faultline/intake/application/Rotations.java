package dev.faultline.intake.application;

import dev.faultline.intake.domain.Binding;
import dev.faultline.intake.domain.Binding.Generation;
import dev.faultline.intake.domain.Binding.Scheme;
import dev.faultline.intake.domain.CredentialProfile;
import dev.faultline.intake.domain.EngineId;
import dev.faultline.intake.domain.EventSource;
import dev.faultline.intake.domain.Login;
import dev.faultline.intake.domain.Passphrases;
import dev.faultline.platform.audit.Audit;
import dev.faultline.platform.tenancy.TenantContext;
import dev.faultline.platform.web.Problems;
import dev.faultline.platform.web.Versions;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
@Transactional
public class Rotations {

  private static final String OBJECT = "credential-profile";
  private static final Duration LONGEST = Duration.ofDays(14);
  private static final int MOST_NAMES = 20;
  private static final int MOST_SOURCES = 10_000;

  private final ProfileStore profiles;
  private final SourceStore sources;
  private final LegacySnmp legacy;
  private final Audit audit;
  private final ApplicationEventPublisher events;
  private final Clock clock;

  Rotations(
      ProfileStore profiles,
      SourceStore sources,
      LegacySnmp legacy,
      Audit audit,
      ApplicationEventPublisher events,
      Clock clock) {
    this.profiles = profiles;
    this.sources = sources;
    this.legacy = legacy;
    this.audit = audit;
    this.events = events;
    this.clock = clock;
  }

  record Started(String userName, Instant until, int sources) {}

  record Ended(Generation kept, String userName, List<String> lockedOut) {}

  public CredentialProfile start(UUID id, String nextUser, Passphrases passphrases) {
    CredentialProfile before = locked(id);
    if (before.rotation() != null) {
      throw Problems.refusal(
          HttpStatus.CONFLICT, "rotation-running", "This login is being changed already.");
    }
    Login next = before.login().ofUser(nextUser);
    refuse(before.login(), next, passphrases);
    UUID tenant = TenantContext.current().orElseThrow();
    Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
    Instant until = now.plus(LONGEST);
    profiles.startRotation(tenant, changed(before, next, now), passphrases, until);
    Map<UUID, Binding> made =
        sourcesOf(id).stream()
            .filter(source -> source.signer(Generation.CURRENT).isPresent())
            .collect(Collectors.toMap(EventSource::id, source -> nextOf(source, nextUser)));
    sources.bind(tenant, made, now);
    audit.record(
        "credential-profile.rotation-started",
        OBJECT,
        id.toString(),
        null,
        new Started(nextUser, until, made.size()),
        null);
    events.publishEvent(new RegistryChanged());
    return profiles.find(id).orElseThrow();
  }

  public void end(UUID id, int version, Generation kept, boolean locksOut) {
    CredentialProfile before = locked(id);
    if (before.version() != version) {
      throw Versions.changedMeanwhile();
    }
    if (before.rotation() == null) {
      throw Problems.refusal(
          HttpStatus.CONFLICT, "no-rotation", "This login is not being changed.");
    }
    List<EventSource> bound =
        sourcesOf(id).stream()
            .filter(source -> source.signer(Generation.NEXT).isPresent())
            .toList();
    List<String> lockedOut =
        bound.stream()
            .filter(source -> isLockedOut(source, kept))
            .map(source -> source.plan().name())
            .toList();
    if (!lockedOut.isEmpty() && !locksOut) {
      throw Problems.refusal(
          HttpStatus.CONFLICT, "devices-locked-out", question(kept, lockedOut, bound.size()));
    }
    Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
    Login login =
        kept == Generation.NEXT
            ? before.login().ofUser(before.rotation().userName())
            : before.login();
    profiles.endRotation(TenantContext.current().orElseThrow(), changed(before, login, now), kept);
    sources.keepOnly(id, kept);
    audit.record(
        "credential-profile.rotation-ended",
        OBJECT,
        id.toString(),
        before.login(),
        new Ended(kept, login.userName(), lockedOut),
        null);
    events.publishEvent(new RegistryChanged());
  }

  private static boolean isLockedOut(EventSource source, Generation kept) {
    Instant next = source.signer(Generation.NEXT).orElseThrow().seenAt();
    Instant old = source.signer(Generation.CURRENT).map(Binding::seenAt).orElse(null);
    boolean usesNext = next != null && (old == null || !old.isAfter(next));
    return usesNext == (kept == Generation.CURRENT);
  }

  private static String question(Generation kept, List<String> lockedOut, int all) {
    String names = lockedOut.stream().limit(MOST_NAMES).collect(Collectors.joining(", "));
    int others = lockedOut.size() - MOST_NAMES;
    return "%d of %d sources %s: %s%s. Their devices would be locked out."
        .formatted(
            lockedOut.size(),
            all,
            kept == Generation.NEXT ? "do not use the new user yet" : "use the new user already",
            names,
            others > 0 ? " and " + others + " more" : "");
  }

  private static Binding nextOf(EventSource source, String user) {
    EngineId engine = source.plan().engineId();
    return source.signer(Generation.CURRENT).orElseThrow().scheme() == Scheme.INFORM_USER
        ? Binding.inform(Generation.NEXT, MadeUsers.one())
        : Binding.engine(Generation.NEXT, engine, user);
  }

  private static CredentialProfile changed(CredentialProfile before, Login login, Instant now) {
    return new CredentialProfile(
        before.id(), login, null, before.inUse(), before.version() + 1, before.createdAt(), now);
  }

  private void refuse(Login login, Login next, Passphrases passphrases) {
    Map<String, String> faults = new LinkedHashMap<>(next.faults());
    if (next.userName().equals(login.userName())) {
      faults.put("userName", "must differ from the user name that the devices have now");
    }
    faults.putAll(passphrases.faults());
    Problems.refuse(faults);
    if (login.isLegacy()) {
      legacy.require("/userName");
    }
  }

  private List<EventSource> sourcesOf(UUID profile) {
    List<EventSource> all = sources.lockAllOf(profile, MOST_SOURCES + 1);
    if (all.size() > MOST_SOURCES) {
      throw Problems.refusal(
          HttpStatus.CONFLICT,
          "too-many-sources",
          "More than 10,000 sources use this profile. Move some of them to another one first.");
    }
    return all;
  }

  private CredentialProfile locked(UUID id) {
    return profiles.lock(id).orElseThrow(Profiles::notFound);
  }
}
