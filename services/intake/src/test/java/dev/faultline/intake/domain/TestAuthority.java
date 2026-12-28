package dev.faultline.intake.domain;

import static java.nio.charset.StandardCharsets.UTF_8;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

public final class TestAuthority {

  public static final String DEVICE = "device";
  public static final String SERVER_ONLY = "server";
  public static final String AUTHORITY = "authority";
  public static final String[] CURVE = {"ec", "-pkeyopt", "ec_paramgen_curve:P-256"};

  private static final DateTimeFormatter TIME =
      DateTimeFormatter.ofPattern("yyyyMMddHHmmss'Z'").withZone(ZoneOffset.UTC);
  private static final String CONFIG =
      """
      [req]
      distinguished_name = names
      [names]
      [ca]
      default_ca = this
      [this]
      database = %1$s/index
      serial = %1$s/serial
      new_certs_dir = %1$s
      certificate = %1$s/ca.pem
      private_key = %1$s/ca.key
      default_md = sha256
      policy = any
      unique_subject = no
      [any]
      commonName = optional
      [authority]
      basicConstraints = critical,CA:TRUE
      keyUsage = critical,keyCertSign
      [narrow]
      basicConstraints = critical,CA:TRUE,pathlen:0
      keyUsage = critical,keyCertSign
      [no-signer]
      basicConstraints = critical,CA:TRUE
      keyUsage = critical,cRLSign
      [device]
      basicConstraints = CA:FALSE
      extendedKeyUsage = clientAuth
      [plain]
      basicConstraints = CA:FALSE
      [server]
      extendedKeyUsage = serverAuth
      [encipher]
      keyUsage = critical,keyEncipherment
      """;

  public record Issued(String certificate, String key, List<String> issuers) {

    public String chain() {
      return certificate + String.join("", issuers);
    }

    public X509Certificate read() {
      return TestAuthority.read(certificate);
    }

    public List<X509Certificate> path() {
      List<X509Certificate> path = new ArrayList<>(List.of(read()));
      issuers.forEach(issuer -> path.add(TestAuthority.read(issuer)));
      return path;
    }
  }

  private final Path folder;
  private final List<String> above;
  private final AtomicInteger number = new AtomicInteger();

  private TestAuthority(List<String> above) {
    this.above = above;
    try {
      folder = Files.createTempDirectory("authority");
      Files.writeString(folder.resolve("config"), CONFIG.formatted(folder));
      Files.writeString(folder.resolve("index"), "");
      Files.writeString(folder.resolve("serial"), "1000");
    } catch (IOException impossible) {
      throw new UncheckedIOException(impossible);
    }
  }

  public static TestAuthority named(String name) {
    return with(name, AUTHORITY, 30, CURVE);
  }

  public static TestAuthority with(String name, String kind, int days, String... key) {
    TestAuthority made = new TestAuthority(List.of());
    List<String> command = new ArrayList<>(List.of("req", "-x509", "-config", "config", "-nodes"));
    command.addAll(List.of("-newkey", key[0]));
    command.addAll(List.of(key).subList(1, key.length));
    command.addAll(List.of("-keyout", "ca.key", "-out", "ca.pem", "-subj", "/CN=" + name));
    command.addAll(List.of("-extensions", kind, "-days", Integer.toString(days)));
    made.openssl(command);
    return made;
  }

  public TestAuthority below(String name) {
    Issued issued = issue("/CN=" + name, AUTHORITY);
    List<String> chain = new ArrayList<>(List.of(pem()));
    chain.addAll(above);
    TestAuthority made = new TestAuthority(chain);
    made.write("ca.pem", issued.certificate());
    made.write("ca.key", issued.key());
    return made;
  }

  public String pem() {
    return text("ca.pem");
  }

  public String key() {
    return text("ca.key");
  }

  public X509Certificate read() {
    return read(pem());
  }

  public String renewed(String name) {
    openssl(
        List.of(
            "req",
            "-x509",
            "-config",
            "config",
            "-key",
            "ca.key",
            "-out",
            "again.pem",
            "-subj",
            "/CN=" + name,
            "-extensions",
            AUTHORITY,
            "-days",
            "60"));
    return text("again.pem");
  }

  public Issued device(String commonName) {
    return issue("/CN=" + commonName, DEVICE);
  }

  public Issued issue(String subject, String kind, String... key) {
    Instant now = Instant.now();
    return issue(subject, kind, now.minusSeconds(60), now.plus(Duration.ofDays(20)), key);
  }

  public Issued issue(String subject, String kind, Instant from, Instant until, String... key) {
    return issue(subject, kind, "sha256", from, until, key);
  }

  public Issued issue(
      String subject, String kind, String digest, Instant from, Instant until, String... key) {
    String name = "issued-" + number.incrementAndGet();
    String[] wanted = key.length == 0 ? CURVE : key;
    List<String> request =
        new ArrayList<>(List.of("req", "-new", "-config", "config", "-nodes", "-newkey"));
    request.addAll(List.of(wanted));
    request.addAll(List.of("-keyout", name + ".key", "-out", name + ".csr", "-subj", subject));
    openssl(request);
    openssl(
        List.of(
            "ca",
            "-batch",
            "-notext",
            "-preserveDN",
            "-config",
            "config",
            "-md",
            digest,
            "-extensions",
            kind,
            "-startdate",
            TIME.format(from),
            "-enddate",
            TIME.format(until),
            "-in",
            name + ".csr",
            "-out",
            name + ".pem"));
    List<String> issuers = new ArrayList<>();
    if (!above.isEmpty()) {
      issuers.add(pem());
      issuers.addAll(above.subList(0, above.size() - 1));
    }
    return new Issued(text(name + ".pem"), text(name + ".key"), issuers);
  }

  private static X509Certificate read(String pem) {
    try {
      return (X509Certificate)
          CertificateFactory.getInstance("X.509")
              .generateCertificate(new ByteArrayInputStream(pem.getBytes(UTF_8)));
    } catch (CertificateException impossible) {
      throw new IllegalStateException(impossible);
    }
  }

  private String text(String file) {
    try {
      return Files.readString(folder.resolve(file));
    } catch (IOException missing) {
      throw new UncheckedIOException(missing);
    }
  }

  private void write(String file, String text) {
    try {
      Files.writeString(folder.resolve(file), text);
    } catch (IOException impossible) {
      throw new UncheckedIOException(impossible);
    }
  }

  private void openssl(List<String> arguments) {
    List<String> command = new ArrayList<>(List.of("openssl"));
    command.addAll(arguments);
    try {
      ProcessBuilder builder =
          new ProcessBuilder(command)
              .directory(folder.toFile())
              .redirectErrorStream(true)
              .redirectOutput(folder.resolve("log").toFile());
      builder.environment().putAll(Map.of("RANDFILE", folder.resolve("random").toString()));
      Process process = builder.start();
      if (!process.waitFor(30, TimeUnit.SECONDS) || process.exitValue() != 0) {
        throw new IllegalStateException(command + ": " + text("log"));
      }
    } catch (IOException failure) {
      throw new UncheckedIOException(failure);
    } catch (InterruptedException stopped) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(stopped);
    }
  }
}
