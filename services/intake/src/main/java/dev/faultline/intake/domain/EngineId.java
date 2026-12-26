package dev.faultline.intake.domain;

import java.util.HexFormat;
import java.util.Locale;
import java.util.regex.Pattern;

public record EngineId(String hex) {

  private static final Pattern FORM = Pattern.compile("(?:[0-9a-f]{2}){5,32}");
  private static final Pattern NOBODY = Pattern.compile("0+|f+");

  public EngineId {
    hex = hex.strip().toLowerCase(Locale.ROOT);
  }

  public static EngineId of(byte[] bytes) {
    return new EngineId(HexFormat.of().formatHex(bytes));
  }

  public boolean isGood() {
    return FORM.matcher(hex).matches() && !NOBODY.matcher(hex).matches();
  }

  public byte[] bytes() {
    return HexFormat.of().parseHex(hex);
  }
}
