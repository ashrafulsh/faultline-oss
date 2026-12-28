alter table event_source
  drop constraint event_source_channel_check,
  add constraint event_source_channel_check
    check (channel in ('SNMP_TRAP', 'SNMP_INFORM', 'SYSLOG_UDP', 'SYSLOG_TLS', 'VES'));

alter table source_binding
  add column secret_hash bytea check (octet_length(secret_hash) = 32),
  add constraint source_binding_secret check (secret_hash is null or scheme = 'VES_USER');
