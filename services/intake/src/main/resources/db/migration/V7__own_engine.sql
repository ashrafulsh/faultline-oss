create table intake_engine (
  instance text primary key check (instance ~ '^[a-z0-9-]{1,40}$'),
  engine_id bytea not null unique check (octet_length(engine_id) between 5 and 32),
  boots int not null check (boots > 0),
  updated_at timestamptz not null
);

grant select, insert, update on intake_engine to intake_app;

alter table source_binding add constraint source_binding_tenant unique (tenant_id, id);

truncate engine_key;
drop index engine_key_engine;
alter table engine_key
  drop constraint engine_key_user,
  drop constraint engine_key_tenant_id_engine_id_fkey,
  drop column user_name,
  add column binding_id uuid not null,
  add constraint engine_key_binding unique (tenant_id, binding_id),
  add foreign key (tenant_id, binding_id) references source_binding (tenant_id, id) on delete cascade;

alter table quarantined_event
  drop constraint quarantined_event_channel_check,
  add constraint quarantined_event_channel_check check (channel in ('SNMP_TRAP', 'SNMP_INFORM'));
