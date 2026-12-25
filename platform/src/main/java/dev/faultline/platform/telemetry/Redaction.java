package dev.faultline.platform.telemetry;

import java.util.regex.Pattern;

public final class Redaction {

  public static final String MASK = "***";

  private static final String NAMES =
      "(?:password|passwd|pwd|passphrase|cookie|secret|token|community|credential|(?:private|priv|auth|api)[_-]?key)";
  private static final Pattern NAMED = Pattern.compile(NAMES, Pattern.CASE_INSENSITIVE);
  private static final Pattern PAIR =
      Pattern.compile(
          "("
              + NAMES
              + "[\\w-]{0,40}+(?:\\\\?[\"'])?+\\s{0,5}+(?:=>|[=:])\\s{0,5}+)"
              + "(?:\\\\\"[^\"]*+(?:\"|$)|\\{[^}]*+(?:}|$)|\"(?:[^\"\\\\]|\\\\.)*+(?:\"|$)|'[^']*+(?:'|$)|\\[[^\\]]*+(?:\\]|$)|[^\\s,;&)}\\]\"'\\[]++)",
          Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
  private static final Pattern ELEMENT =
      Pattern.compile(
          "(" + NAMES + "[\\w-]{0,40}+(?:\\s[^<>]{0,200}+)?+>)[^<]++", Pattern.CASE_INSENSITIVE);
  private static final Pattern LOGIN =
      Pattern.compile("\\b(bearer|basic)\\s{1,5}+[\\w.~+/=-]{8,}+", Pattern.CASE_INSENSITIVE);
  private static final Pattern SIGNED =
      Pattern.compile("eyJ[\\w-]{5,300}+\\.[\\w-]++(?:\\.[\\w-]*+)?+");
  private static final Pattern ADDRESS = Pattern.compile("://[^\\s/@:]{0,200}+:[^\\s@]{1,500}+@");

  private Redaction() {}

  public static boolean isSecret(String name) {
    return NAMED.matcher(name).find();
  }

  public static String clean(String text) {
    String clean = LOGIN.matcher(text).replaceAll("$1 " + MASK);
    clean = SIGNED.matcher(clean).replaceAll(MASK);
    clean = ADDRESS.matcher(clean).replaceAll("://" + MASK + "@");
    clean = ELEMENT.matcher(clean).replaceAll("$1" + MASK);
    return PAIR.matcher(clean).replaceAll("$1" + MASK);
  }
}
