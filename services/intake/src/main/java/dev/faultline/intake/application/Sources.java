package dev.faultline.intake.application;

import dev.faultline.intake.application.SourceStore.Element;
import dev.faultline.intake.domain.Binding;
import dev.faultline.intake.domain.Binding.Scheme;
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
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.ErrorResponseException;

@Component
@Transactional
public class Sources {

  private static final String OBJECT = "event-source";
  private static final String LETTERS = "abcdefghijklmnopqrstuvwxyz0123456789";
  private static final int MADE_LETTERS = 10;

  private final SourceStore store;
  private final ProfileStore profiles;
  private final RangeStore ranges;
  private final LegacySnmp legacy;
  private final Audit audit;
  private final Clock clock;
  private final SecureRandom random = new SecureRandom();

  Sources(
      SourceStore store,
      ProfileStore profiles,
      RangeStore ranges,
      LegacySnmp legacy,
      Audit audit,
      Clock clock) {
    this.store = store;
    this.profiles = profiles;
    this.ranges = ranges;
    this.legacy = legacy;
    this.audit = audit;
    this.clock = clock;
  }

  record Seen(
      String name,
      SourceChannel channel,
      @Nullable UUID profileId,
      @Nullable UUID pollProfileId,
      @Nullable UUID elementId,
      @Nullable String engineId,
      @Nullable String informUser,
      @Nullable String v2cAddress,
      @Nullable String v2cCommunity,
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
          plan.v2cAddress(),
          plan.v2cCommunity(),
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
    return made;
  }

  public EventSource change(UUID id, int version, SourcePlan plan) {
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

  public void remove(UUID id, int version) {
    EventSource before = expected(id, version);
    store.remove(id);
    audit.record("event-source.removed", OBJECT, id.toString(), Seen.of(before), null, null);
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
    Login login = login("/profileId", plan.profileId());
    login("/pollProfileId", plan.pollProfileId());
    SourcePlan standing = before == null ? null : before.plan();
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
      if (ranges.all().stream().noneMatch(range -> range.contains(plan.v2cAddress()))) {
        throw refusal(
            "address-not-yours",
            "/v2cAddress",
            "This address is outside the ranges that the platform gave you.");
      }
    }
    boolean isLow = plan.hasV2c() || login != null && login.isLegacy();
    return new EventSource(
        id,
        plan,
        isLow ? Trust.LOW : Trust.HIGH,
        bindings(plan, login, known, knownV2c),
        version,
        createdAt,
        updatedAt);
  }

  private List<Binding> bindings(
      SourcePlan plan, @Nullable Login login, List<Binding> known, Optional<Binding> knownV2c) {
    List<Binding> bindings = new ArrayList<>();
    if (login != null) {
      bindings.add(
          plan.channel() == SourceChannel.SNMP_TRAP
              ? Binding.engine(plan.engineId(), login.userName())
              : find(known, Scheme.INFORM_USER).orElseGet(this::informUser));
    }
    if (plan.hasV2c()) {
      bindings.add(
          plan.v2cCommunity() == null
              ? knownV2c.orElseThrow().movedTo(plan.v2cAddress())
              : Binding.v2c(plan.v2cCommunity(), plan.v2cAddress()));
    }
    return bindings;
  }

  private static Optional<Binding> find(List<Binding> bindings, Scheme scheme) {
    return bindings.stream().filter(binding -> binding.scheme() == scheme).findFirst();
  }

  private Binding informUser() {
    return Binding.inform(
        random
            .ints(MADE_LETTERS, 0, LETTERS.length())
            .mapToObj(LETTERS::charAt)
            .map(String::valueOf)
            .collect(Collectors.joining("", "fl", "")));
  }

  private @Nullable Login login(String pointer, @Nullable UUID profile) {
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
