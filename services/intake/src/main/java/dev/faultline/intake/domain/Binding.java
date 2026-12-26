package dev.faultline.intake.domain;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

public record Binding(Scheme scheme, String value) {

  public enum Scheme {
    ENGINE_USER,
    INFORM_USER,
    V2C
  }

  private static final char BEFORE_THE_ADDRESS = '@';

  public static Binding engine(EngineId engine, String user) {
    return new Binding(Scheme.ENGINE_USER, engine.hex() + "/" + user);
  }

  public static Binding inform(String user) {
    return new Binding(Scheme.INFORM_USER, user);
  }

  public static Binding v2c(String community, String address) {
    return new Binding(Scheme.V2C, hash(community) + BEFORE_THE_ADDRESS + address);
  }

  public Binding movedTo(String address) {
    return new Binding(scheme, value.substring(0, value.indexOf(BEFORE_THE_ADDRESS) + 1) + address);
  }

  public String address() {
    return value.substring(value.indexOf(BEFORE_THE_ADDRESS) + 1);
  }

  private static String hash(String community) {
    try {
      return HexFormat.of()
          .formatHex(
              MessageDigest.getInstance("SHA-256")
                  .digest(community.getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException impossible) {
      throw new IllegalStateException(impossible);
    }
  }
}
