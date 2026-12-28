package dev.faultline.intake.domain;

import static dev.faultline.intake.domain.SourceChannel.SNMP_INFORM;
import static dev.faultline.intake.domain.SourceChannel.SNMP_TRAP;
import static dev.faultline.intake.domain.SourceChannel.SYSLOG_TLS;
import static dev.faultline.intake.domain.SourceChannel.SYSLOG_UDP;
import static dev.faultline.intake.domain.SourceChannel.VES;
import static org.assertj.core.api.Assertions.assertThat;

import dev.faultline.intake.domain.Binding.Generation;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class SourcePlanTest {

  private static final UUID PROFILE = UUID.randomUUID();
  private static final String ENGINE = "80007ED9050102030405060708";
  private static final String ADDRESS = "10.211.7.10";

  @Test
  void trapNeedsAnEngineWithItsProfileAndAnInformNeedsTheProfileAlone() {
    assertThat(plan(SNMP_TRAP, PROFILE, ENGINE).faults(false)).isEmpty();
    assertThat(plan(SNMP_TRAP, PROFILE, null).faults(false)).containsOnlyKeys("engineId");
    assertThat(plan(SNMP_TRAP, null, ENGINE).faults(false)).containsOnlyKeys("profileId");
    assertThat(plan(SNMP_TRAP, null, null).faults(false)).containsOnlyKeys("profileId");
    assertThat(plan(SNMP_INFORM, PROFILE, null).faults(false)).isEmpty();
    assertThat(plan(SNMP_INFORM, PROFILE, ENGINE).faults(false)).containsOnlyKeys("engineId");
    assertThat(plan(SNMP_INFORM, null, null).faults(false)).containsOnlyKeys("profileId");
    assertThat(plan(null, PROFILE, ENGINE).faults(false)).containsOnlyKeys("channel");
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "",
        "80007ed9",
        "80007ed90",
        "80007ed905a",
        "00000000000000",
        "FFFFFFFFFFFFFF",
        "80007ed9zz",
        "808080808080808080808080808080808080808080808080808080808080808080"
      })
  void engineIdHas5To32BytesThatNameSomebody(String engine) {
    assertThat(plan(SNMP_TRAP, PROFILE, engine).faults(false)).containsOnlyKeys("engineId");
  }

  @Test
  void version2cNeedsAnAddressAndACommunityOrOneThatIsKept() {
    assertThat(v2c(ADDRESS, "invented").faults(false)).isEmpty();
    assertThat(v2c(ADDRESS, null).faults(false)).containsOnlyKeys("v2cCommunity");
    assertThat(v2c(ADDRESS, null).faults(true)).isEmpty();
    assertThat(v2c(ADDRESS, "").faults(true)).containsOnlyKeys("v2cCommunity");
    assertThat(v2c("router", "invented").faults(false)).containsOnlyKeys("v2cAddress");
    assertThat(v2c(null, "invented").faults(true)).containsOnlyKeys("profileId", "v2cCommunity");
  }

  @Test
  void vesNeedsNothingButItsName() {
    assertThat(ves(null, null, null).faults(false)).isEmpty();
    assertThat(
            ves(PROFILE, new SyslogOrigin("a", ADDRESS, null), new TlsOrigin(PROFILE, "a", null))
                .faults(false))
        .containsOnlyKeys("profileId", "syslog", "tls");
  }

  @Test
  void syslogNeedsAHostAndAnAddressAndNothingOfSnmp() {
    SyslogOrigin origin = new SyslogOrigin("NR-ACC-010", ADDRESS, null);
    assertThat(origin).isEqualTo(new SyslogOrigin("nr-acc-010", ADDRESS, "UTC"));
    assertThat(syslog(origin).faults(false)).isEmpty();
    assertThat(syslog(null).faults(false)).containsOnlyKeys("syslog");
    assertThat(syslog(new SyslogOrigin("a@b", "router", "Mars/North")).faults(false))
        .containsOnlyKeys("syslog/host", "syslog/address", "syslog/zone");
    assertThat(
            new SourcePlan(
                    "NR-ACC-010",
                    SYSLOG_UDP,
                    PROFILE,
                    null,
                    null,
                    new EngineId(ENGINE),
                    ADDRESS,
                    "invented",
                    origin,
                    null,
                    true,
                    null)
                .faults(false))
        .containsOnlyKeys("profileId", "engineId", "v2cAddress", "v2cCommunity");
    assertThat(
            new SourcePlan(
                    "NR-1",
                    SNMP_INFORM,
                    PROFILE,
                    null,
                    null,
                    null,
                    null,
                    null,
                    origin,
                    null,
                    true,
                    null)
                .faults(false))
        .containsOnlyKeys("syslog");
  }

  @Test
  void syslogOverTlsNeedsAnAuthorityAndACommonNameAndNothingElse() {
    TlsOrigin origin = new TlsOrigin(PROFILE, "NR-ACC-010, x", null);
    assertThat(origin.zone()).isEqualTo("UTC");
    assertThat(tls(origin, null, null).faults(false)).isEmpty();
    assertThat(tls(null, null, null).faults(false)).containsOnlyKeys("tls");
    assertThat(tls(new TlsOrigin(null, " ", "Mars/North"), null, null).faults(false))
        .containsOnlyKeys("tls/authorityId", "tls/commonName", "tls/zone");
    assertThat(tls(origin, new SyslogOrigin("nr", ADDRESS, null), PROFILE).faults(false))
        .containsOnlyKeys("syslog", "profileId");
    assertThat(
            new SourcePlan(
                    "NR-1",
                    SYSLOG_UDP,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    new SyslogOrigin("nr", ADDRESS, null),
                    origin,
                    true,
                    null)
                .faults(false))
        .containsOnlyKeys("tls");
    assertThat(Binding.tls("ab".repeat(32), "NR/1").user()).isEqualTo("NR/1");
  }

  @Test
  void commonNameHas1To64PrintableSignsOfAscii() {
    for (String name : List.of("", " x", "x ", "ä", "a\tb", "x".repeat(65))) {
      assertThat(tls(new TlsOrigin(PROFILE, name, null), null, null).faults(false))
          .as(name)
          .containsOnlyKeys("tls/commonName");
    }
    assertThat(tls(new TlsOrigin(PROFILE, "x".repeat(64), null), null, null).faults(false))
        .isEmpty();
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "-", "a b", "a@b", "ä", "a/b"})
  void hostHasLettersDigitsAndFewSigns(String host) {
    assertThat(syslog(new SyslogOrigin(host, ADDRESS, null)).faults(false))
        .containsOnlyKeys("syslog/host");
  }

  @Test
  void nameAndIntervalHaveLimits() {
    assertThat(named("NR-AGG_03", 30).faults(false)).isEmpty();
    assertThat(named("-NR", 86_400).faults(false)).containsOnlyKeys("name");
    assertThat(named("N".repeat(65), null).faults(false)).containsOnlyKeys("name");
    assertThat(named("NR", 29).faults(false)).containsOnlyKeys("expectedIntervalSeconds");
    assertThat(named("NR", 86_401).faults(false)).containsOnlyKeys("expectedIntervalSeconds");
  }

  @Test
  void f08T10_textOfAPlanAndItsBindingHideTheCommunity() {
    assertThat(v2c(ADDRESS, "invented").toString()).doesNotContain("invented");
    assertThat(Binding.v2c("invented", ADDRESS).value())
        .doesNotContain("invented")
        .matches("[0-9a-f]{64}@10\\.211\\.7\\.10");
  }

  @Test
  void bindingMovesToAnotherAddressWithItsCommunity() {
    Binding before = Binding.v2c("invented", ADDRESS);

    assertThat(before.movedTo("10.211.7.11")).isEqualTo(Binding.v2c("invented", "10.211.7.11"));
    assertThat(before.address()).isEqualTo(ADDRESS);
  }

  @Test
  void bindingOfAnEngineIsWrittenInSmallLetters() {
    assertThat(Binding.engine(Generation.CURRENT, new EngineId(ENGINE), "nms").value())
        .isEqualTo("80007ed9050102030405060708/nms");
  }

  private static SourcePlan plan(
      @Nullable SourceChannel channel, @Nullable UUID profile, @Nullable String engine) {
    return new SourcePlan(
        "NR-AGG-03",
        channel,
        profile,
        null,
        null,
        engine == null ? null : new EngineId(engine),
        null,
        null,
        null,
        null,
        true,
        null);
  }

  private static SourcePlan v2c(@Nullable String address, @Nullable String community) {
    return new SourcePlan(
        "NR-AGG-03", SNMP_TRAP, null, null, null, null, address, community, null, null, true, null);
  }

  private static SourcePlan syslog(@Nullable SyslogOrigin origin) {
    return new SourcePlan(
        "NR-ACC-010", SYSLOG_UDP, null, null, null, null, null, null, origin, null, true, null);
  }

  private static SourcePlan ves(
      @Nullable UUID profile, @Nullable SyslogOrigin syslog, @Nullable TlsOrigin tls) {
    return new SourcePlan(
        "NR-1", VES, profile, null, null, null, null, null, syslog, tls, true, null);
  }

  private static SourcePlan tls(
      @Nullable TlsOrigin origin, @Nullable SyslogOrigin syslog, @Nullable UUID profile) {
    return new SourcePlan(
        "NR-1", SYSLOG_TLS, profile, null, null, null, null, null, syslog, origin, true, null);
  }

  private static SourcePlan named(String name, @Nullable Integer interval) {
    return new SourcePlan(
        name, SNMP_INFORM, PROFILE, null, null, null, null, null, null, null, true, interval);
  }
}
