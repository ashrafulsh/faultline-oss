package dev.faultline.intake.domain;

public enum SourceChannel {
  SNMP_TRAP,
  SNMP_INFORM,
  SYSLOG_UDP,
  SYSLOG_TLS,
  VES,
  INTERNAL
}
