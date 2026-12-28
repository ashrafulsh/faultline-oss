package dev.faultline.intake.domain;

import static dev.faultline.intake.domain.TestAuthority.AUTHORITY;
import static dev.faultline.intake.domain.TestAuthority.DEVICE;
import static org.assertj.core.api.Assertions.assertThat;

import dev.faultline.intake.application.CertificatePaths;
import dev.faultline.intake.domain.Anchors.Anchor;
import dev.faultline.intake.domain.Anchors.Device;
import dev.faultline.intake.domain.TestAuthority.Issued;
import java.security.cert.X509Certificate;
import java.time.Duration;
import java.time.Instant;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class AnchorsTest {

  private static final UUID VELDMARK = UUID.randomUUID();
  private static final UUID OSTREL = UUID.randomUUID();
  private static final TestAuthority ROOT = TestAuthority.named("Veldmark devices");
  private static final TestAuthority OTHER = TestAuthority.named("Ostrel devices");

  private final Anchors anchors =
      new CertificatePaths(List.of(anchor(VELDMARK, ROOT), anchor(OSTREL, OTHER)));

  @Test
  void f09T10_sameNameUnderTwoAuthoritiesIsTwoDevices() {
    Device ours = found(anchors, ROOT.device("nr-1"));
    Device theirs = found(anchors, OTHER.device("nr-1"));

    assertThat(ours.commonName()).isEqualTo(theirs.commonName()).isEqualTo("nr-1");
    assertThat(ours.anchor().tenant()).isEqualTo(VELDMARK);
    assertThat(theirs.anchor().tenant()).isEqualTo(OSTREL);
    assertThat(ours.anchor().fingerprint())
        .isEqualTo(Certificates.fingerprint(ROOT.read()))
        .matches("[0-9a-f]{64}")
        .isNotEqualTo(theirs.anchor().fingerprint());
  }

  @Test
  void authorityThatNobodyProvedOpensNothingWhateverItsName() {
    TestAuthority sameName = TestAuthority.named("Veldmark devices");

    assertThat(anchors.deviceOf(sameName.device("nr-1").path(), Instant.now())).isEmpty();
    assertThat(Anchors.NONE.deviceOf(ROOT.device("nr-1").path(), Instant.now())).isEmpty();
    assertThat(anchors.deviceOf(List.of(), Instant.now())).isEmpty();
    List<X509Certificate> borrowed =
        List.of(sameName.device("nr-1").read(), ROOT.device("nr-1").read(), ROOT.read());
    assertThat(anchors.deviceOf(borrowed, Instant.now())).isEmpty();
  }

  @Test
  void twoAuthoritiesWithOneNameAreToldApartByTheirKeys() {
    TestAuthority sameName = TestAuthority.named("Veldmark devices");
    Anchors both = new CertificatePaths(List.of(anchor(OSTREL, sameName), anchor(VELDMARK, ROOT)));

    assertThat(found(both, ROOT.device("nr-1")).anchor().tenant()).isEqualTo(VELDMARK);
    assertThat(found(both, sameName.device("nr-1")).anchor().tenant()).isEqualTo(OSTREL);
  }

  @Test
  void nearestAuthorityOfTheChainCounts() {
    TestAuthority middle = ROOT.below("Site devices");
    Issued device = middle.device("nr-1");

    assertThat(found(anchors, device).anchor().tenant()).isEqualTo(VELDMARK);
    Anchors withMiddle =
        new CertificatePaths(List.of(anchor(VELDMARK, ROOT), anchor(OSTREL, middle)));
    assertThat(found(withMiddle, device).anchor().tenant()).isEqualTo(OSTREL);
    assertThat(anchors.deviceOf(List.of(device.read()), Instant.now())).isEmpty();
    TestAuthority narrow = TestAuthority.with("Narrow", "narrow", 30, TestAuthority.CURVE);
    Anchors one = new CertificatePaths(List.of(anchor(VELDMARK, narrow)));
    assertThat(one.deviceOf(narrow.device("nr-1").path(), Instant.now())).isPresent();
    assertThat(one.deviceOf(narrow.below("Under").device("nr-1").path(), Instant.now())).isEmpty();
  }

  @Test
  void deviceIsNoAuthority() {
    Issued device = ROOT.device("nr-1");
    List<X509Certificate> chain = List.of(OTHER.device("x").read(), device.read());

    assertThat(anchors.deviceOf(chain.reversed(), Instant.now())).isPresent();
    assertThat(new CertificatePaths(List.of(anchor(VELDMARK, ROOT))).deviceOf(chain, Instant.now()))
        .isEmpty();
  }

  @Test
  void bothCertificatesHaveToBeValidNow() {
    Issued device =
        ROOT.issue(
            "/CN=nr-1",
            DEVICE,
            Instant.now().minusSeconds(60),
            Instant.now().plus(Duration.ofDays(3)));
    Issued longer =
        ROOT.issue(
            "/CN=nr-1",
            DEVICE,
            Instant.now().minusSeconds(60),
            Instant.now().plus(Duration.ofDays(90)));

    assertThat(anchors.deviceOf(device.path(), Instant.now())).isPresent();
    assertThat(anchors.deviceOf(device.path(), Instant.now().plus(Duration.ofDays(4)))).isEmpty();
    assertThat(anchors.deviceOf(device.path(), Instant.now().minus(Duration.ofDays(1)))).isEmpty();
    assertThat(anchors.deviceOf(longer.path(), Instant.now().plus(Duration.ofDays(29))))
        .isPresent();
    assertThat(anchors.deviceOf(longer.path(), Instant.now().plus(Duration.ofDays(31)))).isEmpty();
  }

  @Test
  void oneCommonNameIsNeeded() {
    assertThat(anchors.deviceOf(ROOT.issue("/O=Veldmark", DEVICE).path(), Instant.now())).isEmpty();
    assertThat(anchors.deviceOf(ROOT.issue("/CN=nr-1/CN=nr-2", DEVICE).path(), Instant.now()))
        .isEmpty();
    assertThat(anchors.deviceOf(ROOT.issue("/CN=nr-1+CN=nr-2", DEVICE).path(), Instant.now()))
        .isEmpty();
    assertThat(found(anchors, ROOT.issue("/O=CN=nr-9/CN=NR-1, x", DEVICE)).commonName())
        .isEqualTo("NR-1, x");
  }

  @ParameterizedTest
  @ValueSource(strings = {TestAuthority.SERVER_ONLY, "encipher"})
  void certificateForAnotherUseIsRefused(String kind) {
    assertThat(anchors.deviceOf(ROOT.issue("/CN=nr-1", kind).path(), Instant.now())).isEmpty();
  }

  @Test
  void certificateWithoutAUseIsGood() {
    assertThat(anchors.deviceOf(ROOT.issue("/CN=nr-1", "plain").path(), Instant.now())).isPresent();
  }

  @Test
  void weakKeysAndOldDigestsAreRefused() {
    Instant from = Instant.now().minusSeconds(60);
    Instant until = Instant.now().plusSeconds(3_600);

    assertThat(anchors.deviceOf(ROOT.issue("/CN=nr-1", DEVICE, "rsa:1024").path(), Instant.now()))
        .isEmpty();
    assertThat(anchors.deviceOf(ROOT.issue("/CN=nr-1", DEVICE, "rsa:2048").path(), Instant.now()))
        .isPresent();
    assertThat(
            anchors.deviceOf(
                ROOT.issue("/CN=nr-1", DEVICE, "sha1", from, until).path(), Instant.now()))
        .isEmpty();
    assertThat(anchors.deviceOf(ROOT.issue("/CN=nr-1", DEVICE, "ed25519").path(), Instant.now()))
        .isPresent();
  }

  @Test
  void chainHasAnEnd() {
    Issued device = ROOT.device("nr-1");

    assertThat(
            anchors.deviceOf(
                Stream.concat(device.path().stream(), Collections.nCopies(5, ROOT.read()).stream())
                    .toList(),
                Instant.now()))
        .isEmpty();
    assertThat(anchors.deviceOf(List.of(device.read(), ROOT.read()), Instant.now())).isPresent();
    assertThat(ROOT.issue("/CN=x", AUTHORITY).read().getBasicConstraints()).isPositive();
  }

  private static Anchor anchor(UUID tenant, TestAuthority authority) {
    return new Anchor(tenant, authority.read());
  }

  private static Device found(Anchors anchors, Issued device) {
    return anchors.deviceOf(device.path(), Instant.now()).orElseThrow();
  }
}
