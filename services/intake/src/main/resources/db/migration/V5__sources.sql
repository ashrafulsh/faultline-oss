create table credential_profile (
  id uuid primary key,
  tenant_id uuid not null,
  name text collate "C" not null check (length(name) between 1 and 80),
  user_name text not null check (user_name ~ '^[A-Za-z0-9._-]{1,32}$'),
  auth_proto text not null check (auth_proto in ('SHA_1', 'SHA_256', 'SHA_384', 'SHA_512')),
  priv_proto text not null check (priv_proto in ('AES_128', 'AES_256')),
  key_extension text not null check (key_extension in ('STANDARD', 'THREE_DES')),
  auth_secret_enc text not null check (auth_secret_enc ~ '^v[0-9]+:'),
  priv_secret_enc text not null check (priv_secret_enc ~ '^v[0-9]+:'),
  version int not null,
  created_at timestamptz not null,
  updated_at timestamptz not null,
  unique (tenant_id, id),
  constraint credential_profile_name unique (tenant_id, name)
);

create table element_endpoint (
  element_id uuid primary key,
  tenant_id uuid not null,
  name text not null,
  address inet,
  port int check (port between 1 and 65535),
  lifecycle text not null check (lifecycle in ('planned', 'installed', 'pendingRemoval', 'removed')),
  version int not null,
  unique (tenant_id, element_id)
);

create table event_source (
  id uuid primary key,
  tenant_id uuid not null,
  name text collate "C" not null check (name ~ '^[A-Za-z0-9][A-Za-z0-9_-]{0,63}$'),
  channel text not null check (channel in ('SNMP_TRAP', 'SNMP_INFORM')),
  profile_id uuid,
  poll_profile_id uuid,
  element_id uuid,
  trust text not null check (trust in ('HIGH', 'LOW')),
  enabled boolean not null,
  expected_interval_s int check (expected_interval_s between 30 and 86400),
  version int not null,
  created_at timestamptz not null,
  updated_at timestamptz not null,
  unique (tenant_id, id),
  constraint event_source_name unique (tenant_id, name),
  foreign key (tenant_id, profile_id) references credential_profile (tenant_id, id),
  foreign key (tenant_id, poll_profile_id) references credential_profile (tenant_id, id),
  foreign key (tenant_id, element_id) references element_endpoint (tenant_id, element_id)
);

create index event_source_profile on event_source (tenant_id, profile_id) where profile_id is not null;
create index event_source_poll_profile on event_source (tenant_id, poll_profile_id)
  where poll_profile_id is not null;
create index event_source_element on event_source (tenant_id, element_id) where element_id is not null;

create table source_binding (
  id uuid primary key,
  tenant_id uuid not null,
  source_id uuid not null,
  generation text not null check (generation in ('CURRENT', 'NEXT')),
  scheme text not null check (scheme in ('ENGINE_USER', 'INFORM_USER', 'V2C', 'SYSLOG_HOST', 'TLS_CN', 'VES_USER', 'FILE_FOLDER')),
  value text collate "C" not null check (length(value) between 1 and 300),
  constraint source_binding_value unique (scheme, value),
  foreign key (tenant_id, source_id) references event_source (tenant_id, id) on delete cascade
);

create index source_binding_source on source_binding (tenant_id, source_id);

create table engine_owner (
  engine_id bytea primary key check (octet_length(engine_id) between 5 and 32),
  tenant_id uuid not null,
  source_id uuid not null,
  created_at timestamptz not null,
  first_authenticated_at timestamptz,
  constraint engine_owner_source unique (tenant_id, source_id),
  foreign key (tenant_id, source_id) references event_source (tenant_id, id) on delete cascade
);

create table tenant_source_range (
  tenant_id uuid not null,
  cidr inet not null,
  primary key (tenant_id, cidr),
  constraint tenant_source_range_overlap exclude using gist (cidr inet_ops with &&)
);

select platform.apply_tenant_policy('credential_profile');
select platform.apply_tenant_policy('element_endpoint');
select platform.apply_tenant_policy('event_source');
select platform.apply_tenant_policy('source_binding');
select platform.apply_tenant_policy('engine_owner');
select platform.apply_tenant_policy('tenant_source_range');

create policy platform_reads on engine_owner for select to intake_platform using (true);

grant select, insert, update, delete on credential_profile, event_source to intake_app;
grant select, insert, update on element_endpoint to intake_app;
grant select, insert, delete on source_binding, engine_owner, tenant_source_range to intake_app;
grant select on engine_owner to intake_platform;
