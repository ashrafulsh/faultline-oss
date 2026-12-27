package dev.faultline.intake;

import static org.assertj.core.api.Assertions.assertThat;

import dev.faultline.intake.application.ClockStore;
import dev.faultline.intake.application.ClockStore.Heard;
import dev.faultline.intake.application.KeyStore;
import dev.faultline.intake.application.KeyStore.Made;
import dev.faultline.intake.application.LiveRegistry;
import dev.faultline.intake.application.QuarantineStore;
import dev.faultline.intake.application.RegistryStore;
import dev.faultline.intake.domain.EngineClock;
import dev.faultline.intake.domain.EngineId;
import dev.faultline.intake.domain.LocalKeys;
import dev.faultline.intake.domain.QuarantinedEvent;
import dev.faultline.intake.domain.Registry;
import dev.faultline.intake.domain.Rejection;
import dev.faultline.intake.domain.SourceChannel;
import dev.faultline.platform.tenancy.TenantContext;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.JsonNode;

@DirtiesContext
class FleetIT extends RegistryTest {

  @Autowired private LiveRegistry live;
  @Autowired private RegistryStore registry;
  @Autowired private KeyStore keys;
  @Autowired private ClockStore clocks;
  @Autowired private QuarantineStore quarantine;
  @Autowired private ApplicationContext context;

  private record Device(UUID source, UUID binding, EngineId engine) {}

  private static final EngineId OWN = new EngineId("80007ed90500");

  @Test
  void f08T09_twoThousandEnginesAreReadyInTime() {
    UUID tenant = operator(false);
    UUID profile = profileOf(tenant);
    List<Device> devices = devices(tenant, profile, 2_000, Instant.now());

    Duration cold = isReadyAfter(devices);
    Duration stored = isReadyAfter(devices);

    System.out.printf("2,000 engines: %s with cold keys, %s with stored keys%n", cold, stored);
    assertThat(rows(tenant, "engine_key")).isEqualTo(2_000);
    assertThat(cold).isLessThan(Duration.ofSeconds(60));
    assertThat(stored).isLessThan(Duration.ofSeconds(5));
  }

  private Duration isReadyAfter(List<Device> devices) {
    AtomicReference<Registry> loaded = new AtomicReference<>();
    long start = System.nanoTime();
    live.follow(OWN, loaded::set);
    Duration taken = Duration.ofNanos(System.nanoTime() - start);
    assertThat(devices).allMatch(device -> loaded.get().device(device.engine()).isPresent());
    return taken;
  }

  @Test
  void fiftyRowsNeedAsManyRoundTripsAsOne() {
    UUID tenant = operator(false);
    UUID profile = profileOf(tenant);
    List<Device> devices = devices(tenant, profile, 50, Instant.now());

    assertThat(
            List.<Function<List<Device>, List<String>>>of(
                some -> trips.during(() -> keepKeys(tenant, profile, some)),
                some -> trips.during(() -> keepClocks(tenant, some)),
                some ->
                    trips.during(() -> quarantine.add(some.stream().map(this::stranger).toList()))))
        .allSatisfy(
            write ->
                assertThat(write.apply(devices))
                    .hasSameSizeAs(write.apply(devices.subList(0, 1)))
                    .isNotEmpty());
    assertThat(rows(tenant, "engine_key")).isEqualTo(50);
    assertThat(rows(tenant, "engine_time")).isEqualTo(50);
    assertThat(rows(tenant, "engine_owner where first_authenticated_at is not null")).isEqualTo(50);
    int before = trips.during(() -> registry.load(OWN)).size();
    devices(tenant, profile, 50, Instant.now());
    assertThat(trips.during(() -> registry.load(OWN))).hasSize(before).isNotEmpty();
  }

  @Test
  void keysOfALoginThatChangedMeanwhileAreNotStored() {
    UUID tenant = operator(false);
    UUID profile = profileOf(tenant);
    Device device = devices(tenant, profile, 1, Instant.now()).getFirst();

    TenantContext.run(
        tenant,
        () ->
            keys.keep(
                tenant,
                List.of(
                    new Made(
                        device.binding(),
                        profile,
                        2,
                        device.engine(),
                        new LocalKeys(new byte[32], new byte[16])))));

    assertThat(rows(tenant, "engine_key")).isZero();
  }

  @Test
  void engineThatNeverSpokeIsFreeAfterSevenDays() {
    UUID tenant = operator(false);
    UUID profile = profileOf(tenant);
    Instant now = Instant.now();
    Device silent =
        devices(tenant, profile, 1, now.minus(Duration.ofDays(7)).minusSeconds(60)).getFirst();
    Device young = devices(tenant, profile, 1, now.minus(Duration.ofDays(6))).getFirst();
    Device heard = devices(tenant, profile, 1, now.minus(Duration.ofDays(30))).getFirst();
    keepClocks(tenant, List.of(heard));

    ReflectionTestUtils.invokeMethod(context.getBean("unusedOwners"), "release");

    Calls admin = admin(tenant);
    assertThat(engineOf(admin, silent)).isEmpty();
    assertThat(engineOf(admin, young)).isEqualTo(young.engine().hex());
    assertThat(engineOf(admin, heard)).isEqualTo(heard.engine().hex());
    JsonNode entry =
        admin
            .get("/api/intake/v1/audit-events?objectId=" + silent.source())
            .body()
            .get("items")
            .get(0);
    assertThat(entry.get("action").asString()).isEqualTo("engine-owner.removed");
    assertThat(entry.get("reason").asString()).contains("7 days");
  }

  private static String engineOf(Calls admin, Device device) {
    return admin.get(Calls.SOURCES + "/" + device.source()).body().path("engineId").asString("");
  }

  private UUID profileOf(UUID tenant) {
    return UUID.fromString(
        admin(tenant).made(Calls.PROFILES, profile("Core routers")).get("id").asString());
  }

  private void keepKeys(UUID tenant, UUID profile, List<Device> devices) {
    LocalKeys made = new LocalKeys(new byte[32], new byte[16]);
    List<Made> all =
        devices.stream()
            .map(device -> new Made(device.binding(), profile, 1, device.engine(), made))
            .toList();
    TenantContext.run(tenant, () -> keys.keep(tenant, all));
  }

  private void keepClocks(UUID tenant, List<Device> devices) {
    EngineClock clock = new EngineClock(1, 1_000, 1_000, Instant.now());
    TenantContext.run(
        tenant,
        () ->
            clocks.keep(
                tenant,
                devices.stream()
                    .collect(
                        Collectors.toMap(
                            Device::engine, device -> new Heard(device.source(), clock)))));
  }

  private QuarantinedEvent stranger(Device device) {
    return new QuarantinedEvent(
        UUID.randomUUID(),
        Instant.now(),
        "2001:db8::7",
        SourceChannel.SNMP_TRAP,
        device.engine().hex() + "/nms",
        Rejection.UNKNOWN_ENGINE,
        device.engine().bytes());
  }

  private List<Device> devices(UUID tenant, UUID profile, int count, Instant since) {
    List<Device> devices =
        IntStream.range(0, count)
            .mapToObj(
                number -> new Device(UUID.randomUUID(), UUID.randomUUID(), new EngineId(engine())))
            .toList();
    String[] sources =
        devices.stream().map(device -> device.source().toString()).toArray(String[]::new);
    String[] bindings =
        devices.stream().map(device -> device.binding().toString()).toArray(String[]::new);
    String[] engines = devices.stream().map(device -> device.engine().hex()).toArray(String[]::new);
    TenantContext.run(
        tenant,
        () ->
            transactions.executeWithoutResult(
                begun -> {
                  database
                      .sql(
                          """
                          insert into event_source
                            (id, tenant_id, name, channel, profile_id, trust, enabled, version,
                             created_at, updated_at)
                          select id, ?, 'S-' || id, 'SNMP_TRAP', ?, 'HIGH', true, 1, now(), now()
                            from unnest(?::uuid[]) as id
                          """)
                      .params(tenant, profile, sources)
                      .update();
                  database
                      .sql(
                          """
                          insert into engine_owner (engine_id, tenant_id, source_id, created_at)
                          select decode(engine, 'hex'), ?, source, ?::timestamptz
                            from unnest(?::text[], ?::uuid[]) as n (engine, source)
                          """)
                      .params(tenant, since.toString(), engines, sources)
                      .update();
                  database
                      .sql(
                          """
                          insert into source_binding
                            (id, tenant_id, source_id, generation, scheme, value)
                          select binding, ?, source, 'CURRENT', 'ENGINE_USER', engine || '/nms'
                            from unnest(?::uuid[], ?::text[], ?::uuid[])
                                   as n (binding, engine, source)
                          """)
                      .params(tenant, bindings, engines, sources)
                      .update();
                }));
    return devices;
  }
}
