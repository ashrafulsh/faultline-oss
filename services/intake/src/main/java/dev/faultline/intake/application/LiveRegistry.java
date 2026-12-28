package dev.faultline.intake.application;

import dev.faultline.intake.application.KeyStore.Made;
import dev.faultline.intake.application.RegistryStore.Engine;
import dev.faultline.intake.application.RegistryStore.Found;
import dev.faultline.intake.domain.EngineId;
import dev.faultline.intake.domain.EngineLogin;
import dev.faultline.intake.domain.LocalKeys;
import dev.faultline.intake.domain.Registry;
import dev.faultline.intake.domain.Sender;
import dev.faultline.platform.tenancy.TenantContext;
import dev.faultline.platform.tenancy.TenantDirectory;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.event.TransactionalEventListener;

@Component
public class LiveRegistry {

  private static final Logger LOG = LoggerFactory.getLogger(LiveRegistry.class);
  private static final Duration OLDEST = Duration.ofSeconds(30);

  private final RegistryStore store;
  private final KeyStore keys;
  private final KeyMaker maker;
  private final TenantDirectory tenants;
  private final Clock clock;
  private final AtomicBoolean changed = new AtomicBoolean();
  private Instant loadedAt = Instant.MIN;
  private volatile @Nullable EngineId own;
  private volatile Registry current = Registry.EMPTY;
  private @Nullable Consumer<Registry> follower;

  LiveRegistry(
      RegistryStore store, KeyStore keys, KeyMaker maker, TenantDirectory tenants, Clock clock) {
    this.store = store;
    this.keys = keys;
    this.maker = maker;
    this.tenants = tenants;
    this.clock = clock;
  }

  public synchronized void follow(EngineId own, Consumer<Registry> follower) {
    this.own = own;
    use(follower);
    this.follower = follower;
  }

  public @Nullable EngineId ownEngine() {
    return own;
  }

  boolean isLoaded() {
    return current != Registry.EMPTY;
  }

  Registry current() {
    return current;
  }

  @TransactionalEventListener
  void on(RegistryChanged event) {
    changed.set(true);
  }

  @Scheduled(fixedDelay = 500, timeUnit = TimeUnit.MILLISECONDS)
  synchronized void refresh() {
    boolean isOld = loadedAt.plus(OLDEST).isBefore(clock.instant());
    if (follower == null || !changed.getAndSet(false) && !isOld) {
      return;
    }
    try {
      use(follower);
    } catch (DataAccessException | TransactionException away) {
      changed.set(true);
      LOG.warn("the event sources of a moment ago stay in use: {}", away.toString());
    }
  }

  private void use(Consumer<Registry> follower) {
    Registry loaded = load();
    follower.accept(loaded);
    current = loaded;
  }

  private Registry load() {
    Instant now = clock.instant();
    Found found = store.load(Objects.requireNonNull(own));
    Set<UUID> legacy = tenants.having("allowLegacySnmp");
    List<EngineLogin> logins =
        withKeys(
            found.engines().stream()
                .filter(
                    engine ->
                        !engine.login().isLegacy() || legacy.contains(engine.sender().tenant()))
                .toList(),
            now);
    Map<String, Sender> communities =
        found.communities().entrySet().stream()
            .filter(entry -> legacy.contains(entry.getValue().tenant()))
            .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
    loadedAt = now;
    return new Registry(
        logins,
        communities,
        found.syslog(),
        found.certificates(),
        found.ves(),
        new CertificatePaths(found.authorities()),
        found.ranges());
  }

  private List<EngineLogin> withKeys(List<Engine> engines, Instant now) {
    Map<Engine, LocalKeys> made =
        engines.parallelStream()
            .filter(engine -> engine.keys() == null)
            .collect(
                Collectors.toConcurrentMap(
                    engine -> engine,
                    engine ->
                        maker.make(
                            engine.login(),
                            Objects.requireNonNull(engine.passphrases()),
                            engine.engine())));
    if (!made.isEmpty()) {
      keep(made);
      LOG.info("keys of {} engines were made", made.size());
    }
    return engines.stream()
        .map(
            engine ->
                new EngineLogin(
                    engine.sender(),
                    engine.channel(),
                    engine.engine(),
                    engine.ownedSince(),
                    engine.clock() == null ? null : engine.clock().at(now),
                    engine.login(),
                    engine.keys() == null ? made.get(engine) : engine.keys()))
        .toList();
  }

  private void keep(Map<Engine, LocalKeys> made) {
    made.entrySet().stream()
        .collect(
            Collectors.groupingBy(
                entry -> entry.getKey().sender().tenant(),
                Collectors.mapping(
                    entry -> made(entry.getKey(), entry.getValue()), Collectors.toList())))
        .forEach((tenant, all) -> TenantContext.run(tenant, () -> keys.keep(tenant, all)));
  }

  private static Made made(Engine engine, LocalKeys keys) {
    return new Made(
        engine.sender().binding(),
        engine.profile(),
        engine.profileVersion(),
        engine.engine(),
        keys);
  }
}
