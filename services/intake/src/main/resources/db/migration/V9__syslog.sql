alter table event_source
  drop constraint event_source_channel_check,
  add constraint event_source_channel_check
    check (channel in ('SNMP_TRAP', 'SNMP_INFORM', 'SYSLOG_UDP')),
  add column syslog_zone text check (length(syslog_zone) between 1 and 64),
  add constraint event_source_syslog_zone check ((channel = 'SYSLOG_UDP') = (syslog_zone is not null));

alter table quarantined_event
  drop constraint quarantined_event_channel_check,
  add constraint quarantined_event_channel_check
    check (channel in ('SNMP_TRAP', 'SNMP_INFORM', 'SYSLOG_UDP')),
  drop constraint quarantined_event_reason_check,
  add constraint quarantined_event_reason_check
    check (reason in ('unknown_engine', 'unknown_user', 'unregistered', 'address_mismatch'));

alter table source_binding drop constraint source_binding_value;
create unique index source_binding_value on source_binding (scheme, value)
  where scheme not in ('V2C', 'SYSLOG_HOST');
create unique index source_binding_value_of_tenant on source_binding (tenant_id, scheme, value)
  where scheme in ('V2C', 'SYSLOG_HOST');
