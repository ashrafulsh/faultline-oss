package dev.faultline.intake.application;

import dev.faultline.intake.domain.Anchors;
import dev.faultline.intake.domain.Certificates;
import java.security.GeneralSecurityException;
import java.security.cert.CertPathValidator;
import java.security.cert.CertificateFactory;
import java.security.cert.CertificateParsingException;
import java.security.cert.PKIXParameters;
import java.security.cert.TrustAnchor;
import java.security.cert.X509Certificate;
import java.time.Instant;
import java.util.Collection;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import javax.naming.InvalidNameException;
import javax.naming.NamingException;
import javax.naming.directory.Attribute;
import javax.naming.ldap.LdapName;
import javax.security.auth.x500.X500Principal;

public final class CertificatePaths implements Anchors {

  private static final int LONGEST_CHAIN = 5;
  private static final int SIGNS = 0;
  private static final Set<String> CLIENT_USES = Set.of("1.3.6.1.5.5.7.3.2", "2.5.29.37.0");

  private final Map<X500Principal, List<Anchor>> byName;

  public CertificatePaths(Collection<Anchor> anchors) {
    byName =
        anchors.stream()
            .collect(
                Collectors.groupingBy(anchor -> anchor.certificate().getSubjectX500Principal()));
  }

  @Override
  public Optional<Device> deviceOf(List<X509Certificate> chain, Instant now) {
    if (chain.isEmpty()
        || chain.size() > LONGEST_CHAIN
        || !mayBeAClient(chain.getFirst())
        || chain.stream().anyMatch(Certificates::hasWeakKey)) {
      return Optional.empty();
    }
    return commonName(chain.getFirst())
        .flatMap(
            name ->
                IntStream.rangeClosed(1, chain.size())
                    .mapToObj(length -> chain.subList(0, length))
                    .flatMap(path -> endsOf(path, now))
                    .findFirst()
                    .map(anchor -> new Device(anchor, name)));
  }

  private Stream<Anchor> endsOf(List<X509Certificate> path, Instant now) {
    return byName.getOrDefault(path.getLast().getIssuerX500Principal(), List.of()).stream()
        .filter(anchor -> isEnd(anchor.certificate(), path, now));
  }

  private static boolean isEnd(X509Certificate authority, List<X509Certificate> path, Instant now) {
    if (!Certificates.isValid(authority, now)
        || authority.getBasicConstraints() < path.size() - 1
        || path.stream().anyMatch(CertificatePaths::hasOldDigest)) {
      return false;
    }
    try {
      PKIXParameters rules = new PKIXParameters(Set.of(new TrustAnchor(authority, null)));
      rules.setRevocationEnabled(false);
      rules.setDate(Date.from(now));
      CertPathValidator.getInstance("PKIX")
          .validate(CertificateFactory.getInstance("X.509").generateCertPath(path), rules);
      return true;
    } catch (GeneralSecurityException refused) {
      return false;
    }
  }

  private static boolean hasOldDigest(X509Certificate certificate) {
    String algorithm = certificate.getSigAlgName().toUpperCase(Locale.ROOT);
    return algorithm.startsWith("SHA1") || algorithm.startsWith("MD");
  }

  private static boolean mayBeAClient(X509Certificate certificate) {
    boolean[] uses = certificate.getKeyUsage();
    try {
      List<String> extended = certificate.getExtendedKeyUsage();
      return (uses == null || uses[SIGNS])
          && (extended == null || extended.stream().anyMatch(CLIENT_USES::contains));
    } catch (CertificateParsingException unreadable) {
      return false;
    }
  }

  private static Optional<String> commonName(X509Certificate certificate) {
    try {
      List<Object> names =
          new LdapName(certificate.getSubjectX500Principal().getName())
              .getRdns().stream()
                  .map(part -> part.toAttributes().get("CN"))
                  .filter(attribute -> attribute != null)
                  .flatMap(CertificatePaths::valuesOf)
                  .toList();
      return names.size() == 1 && names.getFirst() instanceof String name
          ? Optional.of(name)
          : Optional.empty();
    } catch (InvalidNameException unreadable) {
      return Optional.empty();
    }
  }

  private static Stream<Object> valuesOf(Attribute attribute) {
    try {
      return Collections.list(attribute.getAll()).stream().map(Object.class::cast);
    } catch (NamingException impossible) {
      throw new IllegalStateException(impossible);
    }
  }
}
