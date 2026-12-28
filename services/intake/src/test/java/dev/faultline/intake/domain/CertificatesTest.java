package dev.faultline.intake.domain;

import static dev.faultline.intake.domain.TestAuthority.AUTHORITY;
import static dev.faultline.intake.domain.TestAuthority.CURVE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class CertificatesTest {

  private static final TestAuthority GOOD = TestAuthority.named("Veldmark devices");

  @Test
  void oneCertificateIsRead() {
    assertThat(Certificates.read("\r\n " + GOOD.pem().replace("\n", "\r\n") + "\n\n"))
        .isEqualTo(GOOD.read());
    assertThat(Certificates.faultOfAuthority(GOOD.read(), Instant.now())).isEmpty();
  }

  @Test
  void anythingBesideOneCertificateIsRefused() {
    assertRefused(GOOD.pem() + GOOD.pem());
    assertRefused("Certificate:\n" + GOOD.pem());
    assertRefused(GOOD.pem().replace("CERTIFICATE", "TRUSTED CERTIFICATE"));
    assertRefused(null);
    assertRefused("");
    assertRefused(GOOD.pem().replaceFirst("\n[A-Za-z0-9+/]{10}", "\n"));
    assertRefused("-----BEGIN CERTIFICATE-----\nAAAA\n-----END CERTIFICATE-----");
    assertRefused("-----BEGIN CERTIFICATE-----\n%%%%\n-----END CERTIFICATE-----");
    assertRefused(GOOD.pem().replace("\n-----END", "A".repeat(17_000) + "\n-----END"));
    assertThatThrownBy(() -> Certificates.read(GOOD.pem() + GOOD.key()))
        .hasMessageContaining("private key");
  }

  @Test
  void authorityMaySignAndIsValidNow() {
    assertThat(Certificates.faultOfAuthority(GOOD.device("nr-1").read(), Instant.now()))
        .isPresent();
    assertThat(
            Certificates.faultOfAuthority(
                TestAuthority.with("x", "no-signer", 30, CURVE).read(), Instant.now()))
        .isPresent();
    assertThat(Certificates.faultOfAuthority(GOOD.read(), Instant.now().plus(Duration.ofDays(31))))
        .isPresent();
    assertThat(Certificates.faultOfAuthority(GOOD.read(), Instant.now().minus(Duration.ofDays(1))))
        .isPresent();
  }

  @ParameterizedTest
  @ValueSource(strings = {"rsa:1024", "rsa:2047", "ec -pkeyopt ec_paramgen_curve:P-224"})
  void weakKeysAreRefused(String key) {
    assertThat(
            Certificates.faultOfAuthority(
                TestAuthority.with("x", AUTHORITY, 30, key.split(" ")).read(), Instant.now()))
        .hasValueSatisfying(fault -> assertThat(fault).startsWith("needs an RSA key"));
  }

  @ParameterizedTest
  @ValueSource(strings = {"rsa:2048", "ec -pkeyopt ec_paramgen_curve:P-384", "ed25519"})
  void strongKeysAreGood(String key) {
    assertThat(
            Certificates.faultOfAuthority(
                TestAuthority.with("x", AUTHORITY, 30, key.split(" ")).read(), Instant.now()))
        .isEmpty();
  }

  @Test
  void keyHashStaysWhenTheCertificateIsRenewed() {
    assertThat(Certificates.keyHash(Certificates.read(GOOD.renewed("Veldmark devices"))))
        .isEqualTo(Certificates.keyHash(GOOD.read()))
        .hasSize(32)
        .isNotEqualTo(Certificates.keyHash(TestAuthority.named("Veldmark devices").read()));
  }

  private static void assertRefused(String pem) {
    assertThatThrownBy(() -> Certificates.read(pem)).isInstanceOf(IllegalArgumentException.class);
  }
}
