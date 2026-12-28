package dev.faultline.intake.adapter.in.web;

import dev.faultline.intake.adapter.in.web.generated.EventSource;
import dev.faultline.intake.adapter.in.web.generated.EventSourceChange;
import dev.faultline.intake.adapter.in.web.generated.EventSourcePage;
import dev.faultline.intake.adapter.in.web.generated.LoginGeneration;
import dev.faultline.intake.adapter.in.web.generated.NewEventSource;
import dev.faultline.intake.adapter.in.web.generated.RejectionReason;
import dev.faultline.intake.adapter.in.web.generated.SourceAuthority;
import dev.faultline.intake.adapter.in.web.generated.SourceAuthorityList;
import dev.faultline.intake.adapter.in.web.generated.SourceChannel;
import dev.faultline.intake.adapter.in.web.generated.SourceProfile;
import dev.faultline.intake.adapter.in.web.generated.SourceProfilePage;
import dev.faultline.intake.adapter.in.web.generated.SourceRejection;
import dev.faultline.intake.adapter.in.web.generated.SourceUser;
import dev.faultline.intake.adapter.in.web.generated.SourcesApi;
import dev.faultline.intake.adapter.in.web.generated.SyslogOrigin;
import dev.faultline.intake.adapter.in.web.generated.TlsOrigin;
import dev.faultline.intake.adapter.in.web.generated.Trust;
import dev.faultline.intake.adapter.in.web.generated.VesAccess;
import dev.faultline.intake.adapter.in.web.generated.VesSecret;
import dev.faultline.intake.application.Authorities;
import dev.faultline.intake.application.EngineClocks;
import dev.faultline.intake.application.LiveRegistry;
import dev.faultline.intake.application.Position;
import dev.faultline.intake.application.Profiles;
import dev.faultline.intake.application.SourceTraffic;
import dev.faultline.intake.application.SourceTraffic.Latest;
import dev.faultline.intake.application.SourceTraffic.Rejected;
import dev.faultline.intake.application.Sources;
import dev.faultline.intake.domain.Binding;
import dev.faultline.intake.domain.CredentialProfile;
import dev.faultline.intake.domain.EngineId;
import dev.faultline.intake.domain.SourcePlan;
import dev.faultline.intake.domain.TenantAuthority.State;
import dev.faultline.platform.identity.Permission;
import dev.faultline.platform.identity.RequiresPermission;
import dev.faultline.platform.web.Pages;
import dev.faultline.platform.web.Problems;
import dev.faultline.platform.web.Versions;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RestController;

@RestController
class EventSourceController implements SourcesApi {

  private final Sources sources;
  private final EngineClocks clocks;
  private final Profiles profiles;
  private final Authorities authorities;
  private final SourceTraffic traffic;
  private final LiveRegistry registry;
  private final String vesUrl;

  EventSourceController(
      Sources sources,
      EngineClocks clocks,
      Profiles profiles,
      Authorities authorities,
      SourceTraffic traffic,
      LiveRegistry registry,
      @Value("${faultline.ves.url}") String vesUrl) {
    this.sources = sources;
    this.clocks = clocks;
    this.profiles = profiles;
    this.authorities = authorities;
    this.traffic = traffic;
    this.registry = registry;
    this.vesUrl = vesUrl;
  }

  @Override
  @RequiresPermission(Permission.SOURCE_MANAGE)
  public ResponseEntity<EventSourcePage> listEventSources(Integer limit, @Nullable String cursor) {
    Pages<dev.faultline.intake.domain.EventSource> page =
        Pages.of(
            sources.page(
                Pages.after(cursor, Position.START, Fields::position), Pages.oneMoreThan(limit)),
            limit,
            last -> Pages.placeOf(last.plan().name(), last.id()));
    return ResponseEntity.ok(
        new EventSourcePage(page.items().stream().map(this::shown).toList(), page.nextCursor()));
  }

  @Override
  @RequiresPermission(Permission.SOURCE_MANAGE)
  public ResponseEntity<EventSource> createEventSource(String idempotencyKey, NewEventSource body) {
    return answer(
        HttpStatus.CREATED,
        sources.create(
            new SourcePlan(
                body.getName(),
                channel(body.getChannel()),
                body.getProfileId(),
                body.getPollProfileId(),
                body.getElementId(),
                engine(body.getEngineId()),
                body.getV2cAddress(),
                body.getV2cCommunity(),
                syslog(body.getSyslog()),
                tls(body.getTls()),
                enabled(body.getEnabled()),
                body.getExpectedIntervalSeconds())));
  }

  @Override
  @RequiresPermission(Permission.SOURCE_MANAGE)
  public ResponseEntity<EventSource> getEventSource(UUID id) {
    return answer(HttpStatus.OK, sources.get(id));
  }

  @Override
  @RequiresPermission(Permission.SOURCE_MANAGE)
  public ResponseEntity<EventSource> replaceEventSource(
      String ifMatch, UUID id, EventSourceChange body) {
    return answer(
        HttpStatus.OK,
        sources.change(
            id,
            Versions.wanted(ifMatch),
            new SourcePlan(
                body.getName(),
                channel(body.getChannel()),
                body.getProfileId(),
                body.getPollProfileId(),
                body.getElementId(),
                engine(body.getEngineId()),
                body.getV2cAddress(),
                body.getV2cCommunity(),
                syslog(body.getSyslog()),
                tls(body.getTls()),
                enabled(body.getEnabled()),
                body.getExpectedIntervalSeconds())));
  }

  @Override
  @RequiresPermission(Permission.SOURCE_MANAGE)
  public ResponseEntity<Void> removeEventSource(String ifMatch, UUID id) {
    sources.remove(id, Versions.wanted(ifMatch));
    return ResponseEntity.noContent().build();
  }

  @Override
  @RequiresPermission(Permission.SOURCE_MANAGE)
  public ResponseEntity<VesSecret> makeVesSecret(String ifMatch, UUID id) {
    Sources.VesSecret made = sources.makeVesSecret(id, Versions.wanted(ifMatch));
    String user = made.source().vesUser().orElseThrow().value();
    return ResponseEntity.ok()
        .eTag(Versions.tag(made.source().version()))
        .cacheControl(CacheControl.noStore())
        .body(new VesSecret(user, made.value()));
  }

  @Override
  @RequiresPermission(Permission.SOURCE_MANAGE)
  public ResponseEntity<Void> resetEngineTime(String idempotencyKey, UUID id) {
    clocks.reset(id);
    return ResponseEntity.noContent().build();
  }

  @Override
  @RequiresPermission(Permission.SOURCE_MANAGE)
  public ResponseEntity<SourceProfilePage> listSourceProfiles(
      Integer limit, @Nullable String cursor) {
    Pages<CredentialProfile> page =
        Pages.of(
            profiles.page(
                Pages.after(cursor, Position.START, Fields::position), Pages.oneMoreThan(limit)),
            limit,
            last -> Pages.placeOf(last.login().name(), last.id()));
    return ResponseEntity.ok(
        new SourceProfilePage(
            page.items().stream()
                .map(profile -> new SourceProfile(profile.id(), profile.login().name()))
                .toList(),
            page.nextCursor()));
  }

  @Override
  @RequiresPermission(Permission.SOURCE_MANAGE)
  public ResponseEntity<SourceAuthorityList> listSourceAuthorities() {
    return ResponseEntity.ok(
        new SourceAuthorityList(
            authorities.all().stream()
                .filter(authority -> authority.state() == State.VERIFIED)
                .map(authority -> new SourceAuthority(authority.id(), authority.name()))
                .toList()));
  }

  private static dev.faultline.intake.domain.@Nullable SourceChannel channel(
      @Nullable SourceChannel channel) {
    return Fields.same(dev.faultline.intake.domain.SourceChannel.class, channel);
  }

  private static @Nullable EngineId engine(@Nullable String hex) {
    return hex == null ? null : new EngineId(hex);
  }

  private static dev.faultline.intake.domain.@Nullable SyslogOrigin syslog(
      @Nullable SyslogOrigin origin) {
    return origin == null
        ? null
        : new dev.faultline.intake.domain.SyslogOrigin(
            origin.getHost(), origin.getAddress(), origin.getZone());
  }

  private static dev.faultline.intake.domain.@Nullable TlsOrigin tls(@Nullable TlsOrigin origin) {
    return origin == null
        ? null
        : new dev.faultline.intake.domain.TlsOrigin(
            origin.getAuthorityId(), origin.getCommonName(), origin.getZone());
  }

  private static boolean enabled(@Nullable Boolean wanted) {
    if (wanted == null) {
      throw Problems.invalid("/enabled", "enabled must be true or false");
    }
    return wanted;
  }

  private ResponseEntity<EventSource> answer(
      HttpStatus status, dev.faultline.intake.domain.EventSource source) {
    return ResponseEntity.status(status).eTag(Versions.tag(source.version())).body(shown(source));
  }

  private static SourceUser shown(Binding binding) {
    return new SourceUser(
        LoginGeneration.valueOf(binding.generation().name()), binding.user(), binding.seenAt());
  }

  private EventSource shown(dev.faultline.intake.domain.EventSource source) {
    SourcePlan plan = source.plan();
    Latest latest = traffic.of(source);
    Rejected rejected = latest.rejected();
    EngineId own = registry.ownEngine();
    return new EventSource(
        source.id(),
        plan.name(),
        SourceChannel.valueOf(plan.channel().name()),
        plan.profileId(),
        plan.pollProfileId(),
        plan.elementId(),
        plan.engineId() == null ? null : plan.engineId().hex(),
        source.informUser(),
        source.informUser() == null || own == null ? null : own.hex(),
        source.bindings().stream()
            .filter(Binding::isSigned)
            .map(EventSourceController::shown)
            .toList(),
        plan.v2cAddress(),
        plan.syslog() == null
            ? null
            : new SyslogOrigin(plan.syslog().host(), plan.syslog().address())
                .zone(plan.syslog().zone()),
        plan.tls() == null
            ? null
            : new TlsOrigin(plan.tls().authorityId(), plan.tls().commonName())
                .zone(plan.tls().zone()),
        source
            .vesUser()
            .map(user -> new VesAccess(vesUrl, user.value(), user.secretHash() != null))
            .orElse(null),
        Trust.valueOf(source.trust().name()),
        plan.enabled(),
        plan.expectedIntervalSeconds(),
        latest.event(),
        latest.eventsPerMinute(),
        rejected == null
            ? null
            : new SourceRejection(rejected.at(), RejectionReason.valueOf(rejected.reason().name())),
        latest.isClockSuspect(),
        source.version(),
        source.createdAt(),
        source.updatedAt());
  }
}
