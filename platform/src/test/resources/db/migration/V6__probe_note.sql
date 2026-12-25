create table probe_note (
  id uuid primary key,
  tenant_id uuid not null,
  text text not null,
  version int not null default 1
);

select platform.apply_tenant_policy('probe_note');

grant select, insert, update on probe_note to fault_app;
