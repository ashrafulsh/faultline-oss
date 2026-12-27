package dev.faultline.intake.domain;

import java.util.LinkedHashMap;
import java.util.Map;

final class SyslogScanner {

  private static final char NOTHING = '-';
  private static final char ESCAPE = '\\';

  private final String line;
  private int at;

  SyslogScanner(String line) {
    this.line = line;
  }

  String word() {
    int end = line.indexOf(' ', at);
    String word = line.substring(at, end < 0 ? line.length() : end);
    at = end < 0 ? line.length() : end + 1;
    return word.isEmpty() || word.equals("-") ? null : word;
  }

  Map<String, Map<String, String>> structured() {
    if (skip(NOTHING)) {
      return isAtTheEndOfAWord() ? Map.of() : null;
    }
    Map<String, Map<String, String>> all = new LinkedHashMap<>();
    while (skip('[')) {
      String id = name();
      if (id.isEmpty() || !values(all.computeIfAbsent(id, first -> new LinkedHashMap<>()))) {
        return null;
      }
    }
    return !all.isEmpty() && isAtTheEndOfAWord() ? all : null;
  }

  String rest() {
    return at < line.length() ? line.substring(at + 1) : "";
  }

  private boolean values(Map<String, String> values) {
    while (skip(' ')) {
      String name = name();
      if (name.isEmpty() || !skip('=') || !skip('"')) {
        return false;
      }
      String value = quoted();
      if (value == null) {
        return false;
      }
      values.merge(name, value, (first, second) -> first + "," + second);
    }
    return skip(']');
  }

  private String quoted() {
    StringBuilder value = new StringBuilder();
    for (; at < line.length(); at++) {
      char next = line.charAt(at);
      if (next == '"') {
        at++;
        return value.toString();
      }
      if (next == ESCAPE && at + 1 < line.length() && "\"\\]".indexOf(line.charAt(at + 1)) >= 0) {
        at++;
      }
      value.append(line.charAt(at));
    }
    return null;
  }

  private String name() {
    int begin = at;
    while (at < line.length() && " =]\"[".indexOf(line.charAt(at)) < 0) {
      at++;
    }
    return line.substring(begin, at);
  }

  private boolean skip(char wanted) {
    if (at < line.length() && line.charAt(at) == wanted) {
      at++;
      return true;
    }
    return false;
  }

  private boolean isAtTheEndOfAWord() {
    return at == line.length() || line.charAt(at) == ' ';
  }
}
