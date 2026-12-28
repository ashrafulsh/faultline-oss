package dev.faultline.intake.application;

import dev.faultline.intake.application.ProfileStore.Used;
import dev.faultline.intake.application.SourceStore.Element;
import dev.faultline.intake.domain.Binding;
import dev.faultline.intake.domain.Binding.Generation;
import dev.faultline.intake.domain.Binding.Scheme;
import dev.faultline.intake.domain.EngineId;
import dev.faultline.intake.domain.EngineOwner;
import dev.faultline.intake.domain.EventSource;
import dev.faultline.intake.domain.Login;
import dev.faultline.intake.domain.SourceChannel;
import dev.faultline.intake.domain.SourcePlan;
import dev.faultline.intake.domain.Trust;
import dev.faultline.platform.Uuid7;
import dev.faultline.platform.audit.Audit;
import dev.faultline.platform.tenancy.TenantContext;
import dev.faultline.platform.web.Problems;
import dev.faultline.platform.web.Problems.FieldError;
import dev.faultline.platform.web.Versions;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.ErrorResponseException;

@Component
@Transactional
public class Sources {

  private static final String OBJECT = "event-source";
  private static final int MOST_RELEASED = 20;
  private static final Duration TIME_TO_THE_FIRST_MESSAGE = Duration.ofDays(7);

  private final SourceStore store;
  private final ProfileStore profiles;
  private final RangeStore ranges;
  private final AuthorityStore authorities;
  private final ClockStore clocks;
  private final OwnEngineStore own;
  private final LegacySnmp legacy;
  private final Audit audit;
  private final ApplicationEventPublisher events;
  private final Clock clock;

  Sources(
      SourceStore store,
      ProfileStore profiles,
      RangeStore ranges,
      AuthorityStore authorities,
      ClockStore clocks,
      OwnEngineStore own,
      LegacySnmp legacy,
      Audit audit,
      ApplicationEventPublisher events,
      Clock clock) {
    this.store = store;
    this.profiles = profiles;
    this.ranges = ranges;
    this.authorities = authorities;
    this.clocks = clocks;
    this.own = own;
    this.legacy = legacy;
    this.audit = audit;
    this.events = events;
    this.clock = clock;
  }

  public record VesSecret(EventSource source, String value) {

    @Override
    public String toString() {
      return "VesSecret[" + source.id() + "]";
    }
  }

  record Seen(
      String name,
      SourceChannel channel,
      @Nullable UUID profileId,
      @Nullable UUID pollProfileId,
      @Nullable UUID elementId,
      @Nullable String engineId,
      @Nullable String informUser,
      @Nullable String vesUser,
      @Nullable String v2cAddress,
      @Nullable String v2cCommunity,
      @Nullable String syslog,
      @Nullable String tls,
      Trust trust,
      boolean enabled,
      @Nullable Integer expectedIntervalSeconds) {

    static Seen of(EventSource source) {
      SourcePlan plan = source.plan();
      return new Seen(
          plan.name(),
          plan.channel(),
          plan.profileId(),
          plan.pollProfileId(),
          plan.elementId(),
          plan.engineId() == null ? null : plan.engineId().hex(),
          source.informUser(),
          source.vesUser().map(Binding::value).orElse(null),
          plan.v2cAddress(),
          plan.v2cCommunity(),
          plan.syslog() == null ? null : plan.syslog().toString(),
          plan.tls() == null ? null : plan.tls().toString(),
          source.trust(),
          plan.enabled(),
          plan.expectedIntervalSeconds());
    }
  }

  @Transactional(readOnly = true)
  public List<EventSource> page(Position after, int most) {
    return store.page(after, most);
  }

  @Transactional(readOnly = true)
  public EventSource get(UUID id) {
    return store.find(id).orElseThrow(Sources::notFound);
  }

  public EventSource create(SourcePlan plan) {
    UUID tenant = TenantContext.current().orElseThrow();
    Instant now = now();
    EventSource made = checked(Uuid7.at(now), plan, null, 1, now, now);
    store.add(tenant, made);
    audit.record("event-source.created", OBJECT, made.id().toString(), null, Seen.of(made), null);
    events.publishEvent(new RegistryChanged());
    return made;
  }

  public EventSource change(UUID id, int version, SourcePlan plan) {
    profiles.hold(
        Stream.of(plan.profileId(), plan.pollProfileId()).filter(Objects::nonNull).toList());
    EventSource before = expected(id, version);
    EventSource after = checked(id, plan, before, version + 1, before.createdAt(), now());
    if (after.plan().equals(before.plan())
        && after.bindings().containsAll(before.bindings())
        && before.bindings().containsAll(after.bindings())) {
      return before;
    }
    replace("event-source.changed", before, after, null);
    return after;
  }

  public VesSecret makeVesSecret(UUID id, int version) {
    EventSource before = expected(id, version);
    Binding user =
        before
            .vesUser()
            .orElseThrow(
                () -> refusal("no-ves", "/channel", "Only a source of the channel VES has one."));
    String secret = MadeUsers.secret();
    EventSource after =
        new EventSource(
            id,
            before.plan(),
            before.trust(),
            List.of(Binding.ves(user.value(), Binding.hash(secret))),
            version + 1,
            before.createdAt(),
            now());
    replace("event-source.ves-secret-made", before, after, null);
    return new VesSecret(after, secret);
  }

  public void remove(UUID id, int version) {
    EventSource before = expected(id, version);
    store.remove(id);
    audit.record("event-source.removed", OBJECT, id.toString(), Seen.of(before), null, null);
    events.publishEvent(new RegistryChanged());
  }

  public void release(EngineOwner owner, String reason) {
    EventSource before =
        store
            .lock(owner.source())
            .filter(source -> owner.engine().equals(source.plan().engineId()))
            .orElseThrow(Versions::changedMeanwhile);
    List<Binding> kept =
        before.bindings().stream()
            .filter(binding -> binding.scheme() != Scheme.ENGINE_USER)
            .toList();
    EventSource after =
        new EventSource(
            before.id(),
            before.plan().withoutEngine(),
            before.trust(),
            kept,
            before.version() + 1,
            before.createdAt(),
            now());
    replace("engine-owner.removed", before, after, reason);
  }

  EngineId resetEngineTime(UUID id) {
    EventSource source = store.lock(id).orElseThrow(Sources::notFound);
    EngineId engine = source.plan().engineId();
    if (engine == null) {
      throw refusal("no-engine", "/engineId", "This source has no engine ID, so it has no clock.");
    }
    clocks.forget(engine);
    audit.record("event-source.engine-time-reset", OBJECT, id.toString(), null, null, null);
    return engine;
  }

  int releaseUnused() {
    List<EngineOwner> unused =
        store.unused(clock.instant().minus(TIME_TO_THE_FIRST_MESSAGE), MOST_RELEASED);
    unused.forEach(owner -> release(owner, "No signed message came within 7 days"));
    return unused.size();
  }

  public void learn(List<Element> elements) {
    if (!elements.isEmpty()) {
      store.learn(TenantContext.current().orElseThrow(), elements);
    }
  }

  private void replace(
      String action, EventSource before, EventSource after, @Nullable String reason) {
    store.replace(
        TenantContext.current().orElseThrow(),
        before,
        after,
        without(before.bindings(), after.bindings()),
        without(after.bindings(), before.bindings()));
    audit.record(action, OBJECT, before.id().toString(), Seen.of(before), Seen.of(after), reason);
    events.publishEvent(new RegistryChanged());
  }

  private static List<Binding> without(List<Binding> all, Collection<Binding> others) {
    return all.stream().filter(binding -> !others.contains(binding)).toList();
  }

  private EventSource checked(
      UUID id,
      SourcePlan plan,
      @Nullable EventSource before,
      int version,
      Instant createdAt,
      Instant updatedAt) {
    List<Binding> known = before == null ? List.of() : before.bindings();
    Optional<Binding> knownV2c = find(known, Scheme.V2C);
    Problems.refuse(plan.faults(knownV2c.isPresent()));
    Used used = login("/profileId", plan.profileId());
    login("/pollProfileId", plan.pollProfileId());
    Login login = used == null ? null : used.login();
    SourcePlan standing = before == null ? null : before.plan();
    boolean hasSameProfile =
        standing != null && Objects.equals(plan.profileId(), standing.profileId());
    if (plan.engineId() != null && own.has(plan.engineId())) {
      throw Problems.refusal(
          HttpStatus.CONFLICT, "binding-taken", "This engine ID is the one of Faultline itself.");
    }
    boolean hasNewElement =
        plan.elementId() != null
            && (standing == null || !plan.elementId().equals(standing.elementId()));
    if (hasNewElement && !store.hasElement(plan.elementId())) {
      throw refusal("unknown-element", "/elementId", "No managed element has this id.");
    }
    if (login != null && login.isLegacy() && !plan.onlySwitchesOffTheLoginOf(standing)) {
      legacy.require("/profileId");
    }
    if (plan.hasV2c() && !plan.onlySwitchesOffTheAddressOf(standing)) {
      legacy.require("/v2cAddress");
      requireOwn("/v2cAddress", plan.v2cAddress());
    }
    if (plan.syslog() != null && !plan.onlySwitchesOffTheHostOf(standing)) {
      requireOwn("/syslog/address", plan.syslog().address());
    }
    boolean isLow = plan.syslog() != null || plan.hasV2c() || login != null && login.isLegacy();
    return new EventSource(
        id,
        plan,
        isLow ? Trust.LOW : Trust.HIGH,
        bindings(
            plan,
            used,
            certificate(plan, standing, known),
            known.stream()
                .filter(binding -> hasSameProfile || binding.generation() == Generation.CURRENT)
                .toList(),
            knownV2c),
        version,
        createdAt,
        updatedAt);
  }

  private List<Binding> bindings(
      SourcePlan plan,
      @Nullable Used used,
      @Nullable Binding certificate,
      List<Binding> known,
      Optional<Binding> knownV2c) {
    List<Binding> bindings = new ArrayList<>();
    if (used != null) {
      bindings.add(signer(Generation.CURRENT, plan, used.login().userName(), known));
      if (used.nextUser() != null) {
        bindings.add(signer(Generation.NEXT, plan, used.nextUser(), known));
      }
    }
    if (plan.hasV2c()) {
      Binding made =
          plan.v2cCommunity() == null
              ? knownV2c.orElseThrow().movedTo(plan.v2cAddress())
              : Binding.v2c(plan.v2cCommunity(), plan.v2cAddress());
      bindings.add(knownV2c.filter(made::isSameAs).orElse(made));
    }
    if (plan.syslog() != null) {
      Binding made = Binding.syslog(plan.syslog().host(), plan.syslog().address());
      bindings.add(known.stream().filter(made::isSameAs).findFirst().orElse(made));
    }
    if (certificate != null) {
      bindings.add(known.stream().filter(certificate::isSameAs).findFirst().orElse(certificate));
    }
    if (plan.channel() == SourceChannel.VES) {
      bindings.add(
          find(known, Scheme.VES_USER).orElseGet(() -> Binding.ves(MadeUsers.one(), null)));
    }
    return bindings;
  }

  private @Nullable Binding certificate(
      SourcePlan plan, @Nullable SourcePlan standing, List<Binding> known) {
    if (plan.tls() == null) {
      return null;
    }
    if (plan.onlySwitchesOffTheCertificateOf(standing)) {
      return find(known, Scheme.TLS_CN).orElseThrow();
    }
    return authorities
        .use(plan.tls().authorityId())
        .filter(authority -> authority.mayEndAChain(clock.instant()))
        .map(authority -> Binding.tls(authority.fingerprint(), plan.tls().commonName()))
        .orElseThrow(
            () ->
                refusal(
                    "unknown-authority",
                    "/tls/authorityId",
                    "No proven authority that is still valid has this id."));
  }

  private void requireOwn(String pointer, String address) {
    if (ranges.all().stream().noneMatch(range -> range.contains(address))) {
      throw refusal(
          "address-not-yours",
          pointer,
          "This address is outside the ranges that the platform gave you.");
    }
  }

  private static Optional<Binding> find(List<Binding> bindings, Scheme scheme) {
    return bindings.stream().filter(binding -> binding.scheme() == scheme).findFirst();
  }

  private static Binding signer(
      Generation generation, SourcePlan plan, String user, List<Binding> known) {
    if (plan.channel() == SourceChannel.SNMP_INFORM) {
      return known.stream()
          .filter(binding -> binding.scheme() == Scheme.INFORM_USER)
          .filter(binding -> binding.generation() == generation)
          .findFirst()
          .orElseGet(() -> Binding.inform(generation, MadeUsers.one()));
    }
    Binding made = Binding.engine(generation, plan.engineId(), user);
    return known.stream().filter(made::isSameAs).findFirst().orElse(made);
  }

  private @Nullable Used login(String pointer, @Nullable UUID profile) {
    return profile == null
        ? null
        : profiles
            .use(profile)
            .orElseThrow(
                () -> refusal("unknown-profile", pointer, "No credential profile has this id."));
  }

  private EventSource expected(UUID id, int version) {
    EventSource source = store.lock(id).orElseThrow(Sources::notFound);
    if (source.version() != version) {
      throw Versions.changedMeanwhile();
    }
    return source;
  }

  private static ErrorResponseException refusal(String code, String pointer, String detail) {
    return Problems.refusal(
        HttpStatus.UNPROCESSABLE_CONTENT, code, detail, List.of(new FieldError(pointer, detail)));
  }

  private static ErrorResponseException notFound() {
    return Problems.refusal(
        HttpStatus.NOT_FOUND, "source-not-found", "There is no event source with this id.");
  }

  private Instant now() {
    return clock.instant().truncatedTo(ChronoUnit.MICROS);
  }
}
