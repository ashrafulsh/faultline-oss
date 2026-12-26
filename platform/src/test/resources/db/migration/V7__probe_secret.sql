create table probe_secret (
  id uuid primary key,
  tenant_id uuid not null,
  first_enc text not null,
  second_enc text null
);

select platform.apply_tenant_policy('probe_secret');

grant select, insert, update, delete on probe_secret to fault_app;
