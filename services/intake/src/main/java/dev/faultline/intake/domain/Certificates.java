package dev.faultline.intake.domain;

import java.io.ByteArrayInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.PublicKey;
import java.security.cert.CertificateEncodingException;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.interfaces.ECPublicKey;
import java.security.interfaces.EdECPublicKey;
import java.security.interfaces.RSAPublicKey;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class Certificates {

  private static final int LONGEST = 16_384;
  private static final int LINE = 64;
  private static final Pattern PEM =
      Pattern.compile(
          "\\s*-----BEGIN CERTIFICATE-----([A-Za-z0-9+/=\\s]+)-----END CERTIFICATE-----\\s*");
  private static final int NO_AUTHORITY = -1;
  private static final int SIGNS_CERTIFICATES = 5;
  private static final int SHORTEST_RSA = 2_048;
  private static final int LONGEST_RSA = 8_192;
  private static final int SHORTEST_CURVE = 256;

  private Certificates() {}

  public static X509Certificate read(String pem) {
    if (pem != null && pem.contains("PRIVATE KEY-----")) {
      throw new IllegalArgumentException(
          "contains a private key; send only the certificate and replace this key");
    }
    Matcher one = PEM.matcher(pem == null || pem.length() > LONGEST ? "" : pem);
    if (!one.matches()) {
      throw new IllegalArgumentException("must be one certificate as PEM and nothing else");
    }
    try {
      byte[] bytes = Base64.getMimeDecoder().decode(one.group(1));
      X509Certificate read =
          (X509Certificate)
              CertificateFactory.getInstance("X.509")
                  .generateCertificate(new ByteArrayInputStream(bytes));
      if (!MessageDigest.isEqual(bytes, read.getEncoded())) {
        throw new CertificateException();
      }
      return read;
    } catch (CertificateException | IllegalArgumentException unreadable) {
      throw new IllegalArgumentException("is no certificate that can be read");
    }
  }

  public static Optional<String> faultOfAuthority(X509Certificate certificate, Instant now) {
    boolean[] uses = certificate.getKeyUsage();
    if (certificate.getBasicConstraints() == NO_AUTHORITY
        || uses != null && !uses[SIGNS_CERTIFICATES]) {
      return Optional.of("is not the certificate of an authority that may sign certificates");
    }
    if (hasWeakKey(certificate)) {
      return Optional.of("needs an RSA key of 2,048 to 8,192 bits, or a curve of at least 256");
    }
    return isValid(certificate, now)
        ? Optional.empty()
        : Optional.of("has ended, or is not valid yet");
  }

  public static String fingerprint(X509Certificate certificate) {
    return HexFormat.of().formatHex(hash(encoded(certificate)));
  }

  public static String pem(X509Certificate certificate) {
    return "-----BEGIN CERTIFICATE-----\n"
        + Base64.getMimeEncoder(LINE, new byte[] {'\n'}).encodeToString(encoded(certificate))
        + "\n-----END CERTIFICATE-----\n";
  }

  public static byte[] keyHash(X509Certificate certificate) {
    return hash(certificate.getPublicKey().getEncoded());
  }

  public static boolean isValid(X509Certificate certificate, Instant now) {
    return !now.isBefore(certificate.getNotBefore().toInstant())
        && !now.isAfter(certificate.getNotAfter().toInstant());
  }

  public static boolean hasWeakKey(X509Certificate certificate) {
    PublicKey key = certificate.getPublicKey();
    return switch (key) {
      case RSAPublicKey rsa ->
          rsa.getModulus().bitLength() < SHORTEST_RSA || rsa.getModulus().bitLength() > LONGEST_RSA;
      case ECPublicKey curve -> curve.getParams().getOrder().bitLength() < SHORTEST_CURVE;
      case EdECPublicKey _ -> false;
      default -> true;
    };
  }

  private static byte[] encoded(X509Certificate certificate) {
    try {
      return certificate.getEncoded();
    } catch (CertificateEncodingException impossible) {
      throw new IllegalStateException(impossible);
    }
  }

  private static byte[] hash(byte[] bytes) {
    try {
      return MessageDigest.getInstance("SHA-256").digest(bytes);
    } catch (NoSuchAlgorithmException impossible) {
      throw new IllegalStateException(impossible);
    }
  }
}
