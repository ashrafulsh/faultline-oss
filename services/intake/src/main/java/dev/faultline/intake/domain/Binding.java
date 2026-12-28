package dev.faultline.intake.domain;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Locale;

public record Binding(
    Generation generation, Scheme scheme, String value, String secretHash, Instant seenAt) {

  public enum Generation {
    CURRENT,
    NEXT
  }

  public enum Scheme {
    ENGINE_USER,
    INFORM_USER,
    V2C,
    SYSLOG_HOST,
    TLS_CN,
    VES_USER
  }

  private static final char BEFORE_THE_USER = '/';
  private static final char BEFORE_THE_ADDRESS = '@';

  public static Binding engine(Generation generation, EngineId engine, String user) {
    return new Binding(
        generation, Scheme.ENGINE_USER, engine.hex() + BEFORE_THE_USER + user, null, null);
  }

  public static Binding inform(Generation generation, String user) {
    return new Binding(generation, Scheme.INFORM_USER, user, null, null);
  }

  public static Binding v2c(String community, String address) {
    return new Binding(
        Generation.CURRENT, Scheme.V2C, hash(community) + BEFORE_THE_ADDRESS + address, null, null);
  }

  public static Binding syslog(String host, String address) {
    return new Binding(
        Generation.CURRENT,
        Scheme.SYSLOG_HOST,
        host.toLowerCase(Locale.ROOT) + BEFORE_THE_ADDRESS + address,
        null,
        null);
  }

  public static Binding tls(String fingerprint, String commonName) {
    return new Binding(
        Generation.CURRENT, Scheme.TLS_CN, fingerprint + BEFORE_THE_USER + commonName, null, null);
  }

  public static Binding ves(String user, String secretHash) {
    return new Binding(Generation.CURRENT, Scheme.VES_USER, user, secretHash, null);
  }

  public String host() {
    return value.substring(0, value.indexOf(BEFORE_THE_ADDRESS));
  }

  public Binding movedTo(String address) {
    return new Binding(
        generation,
        scheme,
        value.substring(0, value.indexOf(BEFORE_THE_ADDRESS) + 1) + address,
        null,
        null);
  }

  public String address() {
    return value.substring(value.indexOf(BEFORE_THE_ADDRESS) + 1);
  }

  public boolean isSigned() {
    return scheme == Scheme.ENGINE_USER || scheme == Scheme.INFORM_USER;
  }

  public String user() {
    return value.substring(value.indexOf(BEFORE_THE_USER) + 1);
  }

  public boolean isSameAs(Binding other) {
    return generation == other.generation && scheme == other.scheme && value.equals(other.value);
  }

  public static String hash(String secret) {
    try {
      return HexFormat.of()
          .formatHex(
              MessageDigest.getInstance("SHA-256").digest(secret.getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException impossible) {
      throw new IllegalStateException(impossible);
    }
  }
}
