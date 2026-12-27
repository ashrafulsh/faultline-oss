package dev.faultline.intake.domain;

import java.util.Map;

public record Syslog(
    int facility,
    int severity,
    String host,
    String app,
    String procId,
    String msgId,
    Map<String, Map<String, String>> structured,
    String text,
    Parse parse) {

  public enum Parse {
    FULL,
    PARTIAL
  }
}
