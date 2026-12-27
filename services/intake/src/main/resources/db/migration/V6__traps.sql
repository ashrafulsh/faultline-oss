alter table engine_owner add constraint engine_owner_tenant unique (tenant_id, engine_id);

create table engine_key (
  id uuid primary key,
  tenant_id uuid not null,
  profile_id uuid not null,
  engine_id bytea not null,
  user_name text not null,
  auth_key_enc text not null check (auth_key_enc ~ '^v[0-9]+:'),
  priv_key_enc text not null check (priv_key_enc ~ '^v[0-9]+:'),
  constraint engine_key_user unique (profile_id, engine_id, user_name),
  foreign key (tenant_id, profile_id) references credential_profile (tenant_id, id) on delete cascade,
  foreign key (tenant_id, engine_id) references engine_owner (tenant_id, engine_id) on delete cascade
);

create index engine_key_profile on engine_key (tenant_id, profile_id);
create index engine_key_engine on engine_key (tenant_id, engine_id);

create table engine_time (
  engine_id bytea primary key,
  tenant_id uuid not null,
  boots int not null check (boots >= 0),
  engine_time int not null check (engine_time >= 0),
  latest_received int not null check (latest_received >= 0),
  seen_at timestamptz not null,
  foreign key (tenant_id, engine_id) references engine_owner (tenant_id, engine_id) on delete cascade
);

create index engine_time_engine on engine_time (tenant_id, engine_id);

create table quarantined_event (
  id uuid primary key,
  received_at timestamptz not null,
  address inet not null,
  channel text not null check (channel in ('SNMP_TRAP')),
  identity text not null check (length(identity) between 1 and 200),
  reason text not null check (reason in ('unknown_engine', 'unknown_user', 'unregistered')),
  sample bytea check (octet_length(sample) between 1 and 2048)
);

create index quarantined_event_newest on quarantined_event (received_at desc, id desc);

select platform.apply_tenant_policy('engine_key');
select platform.apply_tenant_policy('engine_time');

create policy registry_reads on credential_profile for select to intake_registry using (true);
create policy registry_reads on event_source for select to intake_registry using (true);
create policy registry_reads on source_binding for select to intake_registry using (true);
create policy registry_reads on engine_owner for select to intake_registry using (true);
create policy registry_reads on engine_key for select to intake_registry using (true);
create policy registry_reads on engine_time for select to intake_registry using (true);
create policy registry_reads on tenant_source_range for select to intake_registry using (true);

grant select, insert, update, delete on engine_key, engine_time to intake_app;
grant update (first_authenticated_at) on engine_owner to intake_app;
grant insert on quarantined_event to intake_app;
grant select, delete on quarantined_event to intake_platform;
grant select on credential_profile, event_source, source_binding, engine_owner, engine_key,
  engine_time, tenant_source_range to intake_registry;
