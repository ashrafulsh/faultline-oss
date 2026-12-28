create table tenant_ca (
  id uuid primary key,
  tenant_id uuid not null,
  name text collate "C" not null check (length(name) between 1 and 80),
  pem text not null check (length(pem) <= 16384),
  fingerprint bytea not null check (octet_length(fingerprint) = 32),
  key_hash bytea not null check (octet_length(key_hash) = 32),
  challenge text not null check (length(challenge) between 32 and 64),
  state text not null check (state in ('PENDING', 'VERIFIED', 'DELETED')),
  not_after timestamptz not null,
  version int not null,
  created_at timestamptz not null,
  updated_at timestamptz not null,
  unique (tenant_id, id)
);

create unique index tenant_ca_name on tenant_ca (tenant_id, name) where state <> 'DELETED';
create unique index tenant_ca_own_key on tenant_ca (tenant_id, key_hash) where state <> 'DELETED';
create unique index tenant_ca_proven_key on tenant_ca (key_hash) where state = 'VERIFIED';

select platform.apply_tenant_policy('tenant_ca');
create policy registry_reads on tenant_ca for select to intake_registry using (true);
grant select, insert, update, delete on tenant_ca to intake_app;
grant select on tenant_ca to intake_registry;

alter table event_source
  drop constraint event_source_channel_check,
  add constraint event_source_channel_check
    check (channel in ('SNMP_TRAP', 'SNMP_INFORM', 'SYSLOG_UDP', 'SYSLOG_TLS')),
  drop constraint event_source_syslog_zone,
  add constraint event_source_syslog_zone
    check ((channel in ('SYSLOG_UDP', 'SYSLOG_TLS')) = (syslog_zone is not null)),
  add column authority_id uuid,
  add constraint event_source_authority check ((channel = 'SYSLOG_TLS') = (authority_id is not null)),
  add foreign key (tenant_id, authority_id) references tenant_ca (tenant_id, id);

create index event_source_by_authority on event_source (tenant_id, authority_id)
  where authority_id is not null;

alter table quarantined_event
  drop constraint quarantined_event_channel_check,
  add constraint quarantined_event_channel_check
    check (channel in ('SNMP_TRAP', 'SNMP_INFORM', 'SYSLOG_UDP', 'SYSLOG_TLS'));

drop index source_binding_value;
drop index source_binding_value_of_tenant;
create unique index source_binding_value on source_binding (scheme, value)
  where scheme not in ('V2C', 'SYSLOG_HOST', 'TLS_CN');
create unique index source_binding_value_of_tenant on source_binding (tenant_id, scheme, value)
  where scheme in ('V2C', 'SYSLOG_HOST', 'TLS_CN');
