package dev.faultline.intake;

import dev.faultline.intake.application.AccountStore;
import dev.faultline.intake.application.AddressRanges;
import dev.faultline.intake.application.Authorities;
import dev.faultline.intake.application.ClockStore;
import dev.faultline.intake.application.ClockStore.Heard;
import dev.faultline.intake.application.KeyStore;
import dev.faultline.intake.application.KeyStore.Made;
import dev.faultline.intake.application.Profiles;
import dev.faultline.intake.application.SourceStateStore;
import dev.faultline.intake.application.SourceStore.Element;
import dev.faultline.intake.application.Sources;
import dev.faultline.intake.domain.AccountMinute;
import dev.faultline.intake.domain.AddressRange;
import dev.faultline.intake.domain.AuthProtocol;
import dev.faultline.intake.domain.EngineClock;
import dev.faultline.intake.domain.EngineId;
import dev.faultline.intake.domain.KeyExtension;
import dev.faultline.intake.domain.LocalKeys;
import dev.faultline.intake.domain.Login;
import dev.faultline.intake.domain.Loss;
import dev.faultline.intake.domain.Passphrases;
import dev.faultline.intake.domain.PrivacyProtocol;
import dev.faultline.intake.domain.SourceChannel;
import dev.faultline.intake.domain.SourcePlan;
import dev.faultline.intake.domain.TestAuthority;
import dev.faultline.platform.tenancy.TenantContext;
import dev.faultline.platformtest.TenantIsolation;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.transaction.support.TransactionOperations;

@ContextConfiguration(initializers = IntakeServices.class)
class TenantIsolationIT extends TenantIsolation {

  @Autowired private AccountStore accounts;
  @Autowired private SourceStateStore states;
  @Autowired private Profiles profiles;
  @Autowired private Sources sources;
  @Autowired private AddressRanges ranges;
  @Autowired private Authorities authorities;
  @Autowired private KeyStore keys;
  @Autowired private ClockStore clocks;
  @Autowired private TransactionOperations transactions;
  @Autowired private JdbcClient rows;

  @Override
  protected void writeOneRowIntoEachTable(UUID tenant) {
    TenantContext.run(
        tenant,
        () -> {
          String name = UUID.randomUUID().toString();
          UUID profile =
              profiles
                  .create(
                      new Login(
                          name,
                          "nms",
                          AuthProtocol.SHA_256,
                          PrivacyProtocol.AES_128,
                          KeyExtension.STANDARD),
                      new Passphrases("x".repeat(8), "y".repeat(8)))
                  .id();
          UUID element = UUID.randomUUID();
          sources.learn(List.of(new Element(element, name, null, null, "installed", 1)));
          EngineId engine = new EngineId(RegistryTest.engine());
          UUID source =
              sources
                  .create(
                      new SourcePlan(
                          name,
                          SourceChannel.SNMP_TRAP,
                          profile,
                          null,
                          element,
                          engine,
                          null,
                          null,
                          null,
                          null,
                          true,
                          null))
                  .id();
          authorities.create("Devices", TestAuthority.named(name).pem());
          UUID binding =
              transactions.execute(
                  begun ->
                      rows.sql("select id from source_binding where source_id = ?")
                          .param(source)
                          .query(UUID.class)
                          .single());
          keys.keep(
              tenant,
              List.of(
                  new Made(
                      binding, profile, 1, engine, new LocalKeys(new byte[32], new byte[16]))));
          clocks.keep(
              tenant, Map.of(engine, new Heard(source, new EngineClock(1, 1, 1, Instant.now()))));
          ranges.replace(
              AddressRange.tag(ranges.ofThisTenant()),
              List.of(tenant.equals(VELDMARK) ? "10.211.7.0/25" : "10.211.7.128/25"));
          accounts.add(
              new AccountStore.Entry(
                  UUID.randomUUID(),
                  Instant.EPOCH,
                  Instant.EPOCH,
                  List.of(new AccountMinute(tenant, source, Instant.EPOCH, 1, 1, 0, 0, 0, 0)),
                  List.of(
                      new Loss(
                          tenant,
                          source,
                          null,
                          Instant.EPOCH,
                          Loss.Reason.QUEUE_FULL,
                          Instant.EPOCH,
                          Instant.EPOCH,
                          1)),
                  Map.of(),
                  List.of()));
          states.heard(List.of(new SourceStateStore.Heard(source, tenant, Instant.now(), false)));
          transactions.executeWithoutResult(begun -> writeSharedRows(tenant));
        });
  }
}
